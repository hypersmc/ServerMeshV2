package com.servermesh.gateway.interaction;

import com.servermesh.common.blockentity.BlockEntityContainerSlots;
import com.servermesh.common.blockentity.BlockEntityGuiState;
import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.blockentity.BlockEntityRequest;
import com.servermesh.common.blockentity.BlockEntityResponse;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.blockentity.BlockEntityUpdateRequest;
import com.servermesh.common.blockentity.BlockEntityUpdateResponse;
import com.servermesh.common.entity.EntityTransferRequest;
import com.servermesh.common.entity.EntityTransferResponse;
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.common.workstation.WorkstationDataCodec;
import com.servermesh.common.workstation.WorkstationSnapshot;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.block.PaperLiveBlockBridge;
import com.servermesh.gateway.chunk.ChunkSnapshotApplier;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.inventory.AnimatedContainerInventory;
import com.servermesh.gateway.inventory.BrewingStandRules;
import com.servermesh.gateway.inventory.ContainerGuiAnimationApplier;
import com.servermesh.gateway.inventory.ContainerGuiAnimationPoller;
import com.servermesh.gateway.inventory.ContainerSession;
import com.servermesh.gateway.inventory.CrafterPreviewBridge;
import com.servermesh.gateway.inventory.CrafterSlotStateBridge;
import com.servermesh.gateway.inventory.GatewayPotionItemBridge;
import com.servermesh.gateway.inventory.GatewayWorkstationInventories;
import com.servermesh.gateway.inventory.GatewayBeaconInventory;
import com.servermesh.gateway.inventory.GatewayInventorySlots;
import com.servermesh.gateway.inventory.ContainerShiftTransactionHandler;
import com.servermesh.gateway.inventory.ItemStackTransfer;
import com.servermesh.gateway.inventory.ItemMoveResult;
import com.servermesh.gateway.inventory.PendingInventoryDrop;
import com.servermesh.gateway.inventory.SpecialGuiRules;
import com.servermesh.gateway.inventory.StonecutterRecipeBridge;
import com.servermesh.gateway.inventory.WorkstationDefinition;
import com.servermesh.gateway.inventory.WorkstationGuiPropertyBridge;
import com.servermesh.gateway.inventory.WorkstationSession;
import com.servermesh.gateway.inventory.WorkstationShiftTransactionHandler;
import com.servermesh.gateway.inventory.WorkstationSnapshotCodec;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerRespawnResolver;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.portal.PortalPreviewManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.event.inventory.InventoryClickEvent;
import net.minestom.server.event.inventory.InventoryCloseEvent;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;
import net.minestom.server.instance.block.BlockFace;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowButtonPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerBlockPlacementPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerDiggingPacket;
import net.minestom.server.network.packet.server.play.AcknowledgeBlockChangePacket;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.potion.Potion;
import net.minestom.server.potion.PotionEffect;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Routes client block mutations to the shard that owns the target block coordinate.
 *
 * This class intentionally hooks the raw client packets rather than Minestom's higher-level
 * PlayerBlockPlaceEvent/PlayerBlockBreakEvent. Modern Minecraft clients predict block changes
 * and tag those predictions with a sequence number. If the gateway cancels the high-level event
 * but does not acknowledge that sequence, the client can keep pending predicted changes and flush
 * them later on an unrelated right-click. That produced the "blocks only appear after another
 * click" behaviour in the first routing build.
 *
 * The gateway now owns the acknowledgement path:
 *   1. cancel the raw packet so Minestom does not perform a normal local mutation,
 *   2. register the client's prediction sequence,
 *   3. reconcile authoritative Paper states,
 *   4. acknowledge only the completed prefix of the client prediction stream.
 */
public final class BlockInteractionRouter implements AutoCloseable {

    private static final double PLAYER_EYE_HEIGHT_BLOCKS = 1.62D;
    private static final double INVENTORY_DROP_FORWARD_OFFSET = 0.30D;
    private static final double INVENTORY_DROP_FORWARD_VELOCITY = 0.32D;
    private static final double INVENTORY_DROP_UPWARD_VELOCITY = 0.10D;
    private static final double INVENTORY_DROP_RANDOM_SPREAD = 0.02D;
    private static final long GUI_ANIMATION_POLL_INTERVAL_MILLIS = 200L;
    private static final long[] THROUGH_PORTAL_PREDICTION_RESTORE_DELAYS_MILLIS = {50L, 150L};
    private static final long[] THROUGH_PORTAL_BUTTON_REFRESH_DELAYS_MILLIS = {250L, 750L, 1200L, 1700L};
    private static final long[] THROUGH_PORTAL_INTERACT_REFRESH_DELAYS_MILLIS = {50L, 150L, 300L};
    private static final Set<String> BEACON_PAYMENT_ITEMS = Set.of(
            "minecraft:iron_ingot",
            "minecraft:gold_ingot",
            "minecraft:diamond",
            "minecraft:emerald",
            "minecraft:netherite_ingot");

    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final InstanceContainer instance;
    private final GatewayDimensionInstances dimensionInstances;
    private final BlockEntityStore blockEntityStore;
    private PlayerRespawnResolver playerRespawnResolver;
    private volatile PaperLiveBlockBridge doorInteractionBridge;

    public void setDoorInteractionBridge(PaperLiveBlockBridge doorBridge) {
        this.doorInteractionBridge = doorBridge;
    }
    private volatile java.util.function.Function<UUID, String> paperInventoryShard = id -> null;

    public void setPaperInventoryShardResolver(java.util.function.Function<UUID, String> resolver) {
        this.paperInventoryShard = java.util.Objects.requireNonNull(resolver);
    }
    @FunctionalInterface
    public interface NativeContainerOpener {
        boolean open(Player player, String shardId, ClientPlayerBlockPlacementPacket packet);
    }
    private volatile NativeContainerOpener nativeContainerOpener = (player, shard, packet) -> false;

    public void setNativeContainerOpener(NativeContainerOpener opener) {
        nativeContainerOpener = java.util.Objects.requireNonNull(opener);
    }

    @FunctionalInterface
    public interface NativeBlockUseSender {
        boolean send(Player player, String shardId, ClientPlayerBlockPlacementPacket packet,
                     java.util.function.Consumer<Boolean> completion);
    }
    private volatile NativeBlockUseSender nativeBlockUseSender = (player, shard, packet, completion) -> false;

    public void setNativeBlockUseSender(NativeBlockUseSender sender) {
        nativeBlockUseSender = java.util.Objects.requireNonNull(sender);
    }

    private volatile PortalPreviewManager portalPreviewManager;
    private final PlayerDimensionManager playerDimensions;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService throughPortalRefreshExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-through-portal-preview-refresh");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong sequence = new AtomicLong();
    private final Map<Player, PredictionAcknowledgements> predictions = new ConcurrentHashMap<>();
    private final Map<Player, CompletableFuture<Void>> mutationTails = new ConcurrentHashMap<>();
    private final Map<String, Long> recentBlockInteractions = new ConcurrentHashMap<>();
    private final Map<UUID, BreakSession> blockBreakSessionsByPlayer = new ConcurrentHashMap<>();
    private final Map<Inventory, ContainerSession> containerSessionsByInventory = new ConcurrentHashMap<>();
    private final Map<UUID, ContainerSession> containerSessionsByPlayer = new ConcurrentHashMap<>();
    private final Map<Long, Set<ContainerSession>> containerSessionsByPosition = new ConcurrentHashMap<>();
    private final Map<Inventory, UUID> virtualGuiOwnersByInventory = new ConcurrentHashMap<>();
    private final Map<UUID, Inventory> virtualGuiByPlayer = new ConcurrentHashMap<>();
    private final Map<Inventory, WorkstationSession> workstationSessionsByInventory = new ConcurrentHashMap<>();
    private final Map<UUID, WorkstationSession> workstationSessionsByPlayer = new ConcurrentHashMap<>();
    private final ContainerShiftTransactionHandler shiftTransactionHandler = new ContainerShiftTransactionHandler();
    private final ContainerGuiAnimationApplier guiAnimationApplier = new ContainerGuiAnimationApplier();
    private final GatewayPotionItemBridge potionItemBridge = new GatewayPotionItemBridge();
    private final WorkstationSnapshotCodec workstationSnapshotCodec = new WorkstationSnapshotCodec(potionItemBridge);
    private final StonecutterRecipeBridge stonecutterRecipeBridge = new StonecutterRecipeBridge(potionItemBridge);
    private final WorkstationGuiPropertyBridge workstationGuiPropertyBridge = new WorkstationGuiPropertyBridge();
    private final WorkstationShiftTransactionHandler workstationShiftTransactionHandler = new WorkstationShiftTransactionHandler();
    private final CrafterPreviewBridge crafterPreviewBridge = new CrafterPreviewBridge();
    private final CrafterSlotStateBridge crafterSlotStateBridge = new CrafterSlotStateBridge();
    private final ContainerGuiAnimationPoller guiAnimationPoller;

    public BlockInteractionRouter(GatewayConfig config,
                           RegionDirectory directory,
                           MeshNodeClient shardClient,
                           ShardHealthMonitor healthMonitor,
                           InstanceContainer instance,
                           BlockEntityStore blockEntityStore,
                           PlayerDimensionManager playerDimensions) {
        this(config, directory, shardClient, healthMonitor, GatewayDimensionInstances.single(instance, config), blockEntityStore, playerDimensions);
    }

    public BlockInteractionRouter(GatewayConfig config,
                           RegionDirectory directory,
                           MeshNodeClient shardClient,
                           ShardHealthMonitor healthMonitor,
                           GatewayDimensionInstances dimensionInstances,
                           BlockEntityStore blockEntityStore,
                           PlayerDimensionManager playerDimensions) {
        this.config = config;
        this.directory = directory;
        this.shardClient = shardClient;
        this.healthMonitor = healthMonitor;
        this.dimensionInstances = java.util.Objects.requireNonNull(dimensionInstances, "dimensionInstances");
        this.instance = this.dimensionInstances.defaultInstance();
        this.blockEntityStore = blockEntityStore;
        this.playerDimensions = playerDimensions == null ? new PlayerDimensionManager(config) : playerDimensions;
        this.blockEntityStore.addUpsertListener(this::handleAuthoritativeBlockEntitySnapshot);
        this.guiAnimationPoller = new ContainerGuiAnimationPoller(
                directory,
                shardClient,
                healthMonitor,
                blockEntityStore,
                () -> containerSessionsByPlayer.values(),
                sequence,
                executor,
                GUI_ANIMATION_POLL_INTERVAL_MILLIS,
                this.playerDimensions,
                guiAnimationApplier);
        this.guiAnimationPoller.start();
    }

    public void setPlayerRespawnResolver(PlayerRespawnResolver playerRespawnResolver) {
        this.playerRespawnResolver = playerRespawnResolver;
    }

    public void setPortalPreviewManager(PortalPreviewManager portalPreviewManager) {
        this.portalPreviewManager = portalPreviewManager;
    }

    private InstanceContainer instanceFor(Player player) {
        return dimensionInstances.instanceFor(player, playerDimensions);
    }

    private InstanceContainer instanceFor(String dimension) {
        return dimensionInstances.instance(dimension);
    }

    private boolean beaconDebugEnabled() {
        return config != null && config.beaconWorkstationDebug;
    }

    private void beaconDebug(String format, Object... args) {
        if (!beaconDebugEnabled()) {
            return;
        }
        try {
            System.out.printf("[gateway][beacon-trace] " + format + "%n", args);
        } catch (Throwable e) {
            System.out.println("[gateway][beacon-trace] log-format-failed: " + e.getMessage());
        }
    }

    private boolean stonecutterDebugEnabled() {
        return config != null && config.stonecutterWorkstationDebug;
    }

    private void stonecutterDebug(String format, Object... args) {
        if (!stonecutterDebugEnabled()) {
            return;
        }
        try {
            System.out.printf("[gateway][stonecutter-trace] " + format + "%n", args);
        } catch (Throwable e) {
            System.out.println("[gateway][stonecutter-trace] log-format-failed: " + e.getMessage());
        }
    }

    private boolean isBeaconSession(WorkstationSession session) {
        return session != null && session.definition == WorkstationDefinition.BEACON;
    }

    private String describeWorkstationSession(WorkstationSession session) {
        if (session == null) {
            return "session=null";
        }
        return "player=" + session.playerId
                + " pos=" + session.position.blockX() + "," + session.position.blockY() + "," + session.position.blockZ()
                + " shard=" + session.shardId
                + " blockType=" + session.blockType
                + " definition=" + session.definition
                + " window=" + (session.inventory == null ? "null" : session.inventory.getWindowId())
                + " closed=" + session.closed
                + " inFlight=" + session.inFlight
                + " queuedAction=" + session.queuedAction
                + " queuedReason=" + session.queuedReason
                + " refreshQueued=" + session.refreshQueued
                + " selectedRecipeKey=" + session.selectedRecipeKey
                + " locallySelectedRecipeKey=" + session.locallySelectedRecipeKey
                + " actionData=" + session.actionData;
    }

    private String describeGatewayStack(ItemStack stack) {
        if (ItemStackTransfer.isEmptyItem(stack)) {
            return "empty";
        }
        return ItemStackTransfer.materialKey(stack) + "x" + stack.amount();
    }

    private String describeSnapshotItems(List<BlockEntityItemSnapshot> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            BlockEntityItemSnapshot item = items.get(i);
            if (i > 0) {
                builder.append(", ");
            }
            if (item == null) {
                builder.append("null");
            } else {
                builder.append("slot=").append(item.slot())
                        .append(' ').append(item.item()).append('x').append(item.amount());
                if (item.itemData() != null) {
                    builder.append(" data=").append(item.itemData());
                }
                if (item.displayName() != null) {
                    builder.append(" name=").append(item.displayName());
                }
            }
        }
        return builder.append(']').toString();
    }

    private String describeWorkstationSnapshot(WorkstationSnapshot snapshot) {
        if (snapshot == null) {
            return "snapshot=null";
        }
        return "rev=" + snapshot.revision()
                + " selected=" + snapshot.selectedRecipeKey()
                + " guiData=" + snapshot.guiData()
                + " items=" + describeSnapshotItems(snapshot.items());
    }


    public boolean denyPacketBecausePlayerFrozen(PlayerPacketEvent event, String reason) {
        ClientPacket packet = event.getPacket();
        Player player = event.getPlayer();

        if (packet instanceof ClientPlayerBlockPlacementPacket place) {
            event.setCancelled(true);
            if (!beginPrediction(player, place.sequence())) return true;
            BlockVec clicked = place.blockPosition().asBlockVec();
            BlockVec target = placedBlockPosition(place.blockPosition(), place.blockFace(), null);
            resendCurrentBlock(player, clicked.blockX(), clicked.blockY(), clicked.blockZ());
            resendCurrentBlock(player, target.blockX(), target.blockY(), target.blockZ());
            finishSynchronousPrediction(player, place.sequence());
            sendActionBar(player, Component.text(reason));
            return true;
        }

        if (packet instanceof ClientPlayerDiggingPacket dig) {
            if (dig.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING
                    || dig.status() == ClientPlayerDiggingPacket.Status.FINISHED_DIGGING
                    || dig.status() == ClientPlayerDiggingPacket.Status.CANCELLED_DIGGING) {
                event.setCancelled(true);
                if (!beginPrediction(player, dig.sequence())) return true;
                Point pos = dig.blockPosition();
                resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
                finishSynchronousPrediction(player, dig.sequence());
                sendActionBar(player, Component.text(reason));
                return true;
            }
        }

        return false;
    }

    public void handlePacket(PlayerPacketEvent event) {
        ClientPacket packet = event.getPacket();
        if (handleSpecialWorkstationPacket(event.getPlayer(), packet)) {
            // Most special menu packets are observed but not cancelled so Minestom can
            // keep harmless local UI state such as the anvil text field. Beacon confirm
            // is different: Minestom's local beacon menu can consume the payment slot
            // before Paper has accepted/persisted the selected effect. ServerMesh owns
            // beacon payment authority, so the packet must be cancelled and the Paper
            // response will either consume the payment or restore/keep the slot.
            if (isBeaconEffectPacket(packet)) {
                beaconDebug("packet cancelling local Minestom beacon processing player=%s packet=%s",
                        event.getPlayer() == null ? null : event.getPlayer().getUuid(),
                        packet.getClass().getName());
                event.setCancelled(true);
            }
            return;
        }
        if (packet instanceof ClientClickWindowButtonPacket button) {
            WorkstationSession session = event.getPlayer() == null ? null : workstationSessionsByPlayer.get(event.getPlayer().getUuid());
            WorkstationDefinition definition = session == null ? null : session.definition;
            if (handleWorkstationButtonPacket(event.getPlayer(), button)) {
                if (definition == WorkstationDefinition.STONECUTTER) {
                    // Stonecutter selection is gateway-owned menu state backed by Paper recipe
                    // options. Cancelling prevents Minestom's local StonecutterMenu from clearing
                    // or replacing the result preview after ServerMesh applies the selected option.
                    event.setCancelled(true);
                }
                return;
            }
        }
        if (packet instanceof ClientPlayerBlockPlacementPacket place) {
            event.setCancelled(true);
            Player player = event.getPlayer();
            if (!beginPrediction(player, place.sequence())) return;
            try { handlePlacementPacket(player, place); }
            finally { finishSynchronousPrediction(player, place.sequence()); }
            return;
        }

        if (packet instanceof ClientPlayerDiggingPacket dig) {
            if (dig.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING
                    || dig.status() == ClientPlayerDiggingPacket.Status.FINISHED_DIGGING
                    || dig.status() == ClientPlayerDiggingPacket.Status.CANCELLED_DIGGING) {
                event.setCancelled(true);
                Player player = event.getPlayer();
                if (!beginPrediction(player, dig.sequence())) return;
                try { handleDiggingPacket(player, dig); }
                finally { finishSynchronousPrediction(player, dig.sequence()); }
            }
        }
    }

    private void handlePlacementPacket(Player player, ClientPlayerBlockPlacementPacket packet) {
        BlockVec clickedPosition = packet.blockPosition().asBlockVec();
        Block clickedBlock = instanceFor(player).getBlock(clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ(), Condition.NONE);
        if (handleThroughPortalPlacementPacket(player, packet, clickedPosition)) return;
        if (!player.isSneaking() && isBedBlock(clickedBlock)) {
            if (!isWithinInteractionReach(player, clickedPosition)) {
                resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
                sendActionBar(player, Component.text("Mesh bed use denied: too far away"));
                return;
            }
            if (packet.hand() == PlayerHand.OFF) {
                return;
            }
            if (isDuplicateBlockInteraction(player, clickedPosition)) {
                return;
            }
            if (playerRespawnResolver != null && playerRespawnResolver.handleBedUse(player, playerDimensions.dimension(player), clickedPosition, clickedBlock, ownerShardId(playerDimensions.dimension(player), clickedPosition.blockX(), clickedPosition.blockZ()))) {
                return;
            }
        }
        if (!player.isSneaking() && isMeshGuiOpeningBlock(clickedBlock)) {
            if (!isWithinInteractionReach(player, clickedPosition)) {
                resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
                sendActionBar(player, Component.text("Mesh GUI open denied: too far away"));
                return;
            }
            if (packet.hand() == PlayerHand.OFF) {
                return;
            }
            if (isDuplicateBlockInteraction(player, clickedPosition)) {
                return;
            }
            String dimension = playerDimensions.dimension(player);
            String owner = ownerShardId(dimension, clickedPosition.blockX(), clickedPosition.blockZ());
            ContainerAuthorityPolicy.Route route = ContainerAuthorityPolicy.select(
                    config.backendPlayerSessionsEnabled && config.backendPlayerInventoryAuthorityEnabled,
                    config.backendPlayerContainerRelayEnabled, paperInventoryShard.apply(player.getUuid()), owner, false);
            switch (route) {
                case NATIVE -> {
                    if (!nativeContainerOpener.open(player, owner, packet)) {
                        sendActionBar(player, Component.text("Mesh menu unavailable: Paper menu session not ready"));
                    }
                }
                case DENY -> sendActionBar(player, Component.text("Mesh menu requires local Paper inventory authority"));
                case LEGACY -> {
                    if (isPaperBackedContainerBlock(clickedBlock)) {
                        routeContainerOpen(player, clickedPosition, packet.sequence());
                    } else if (isWorkstationGuiOpeningBlock(clickedBlock)) {
                        openWorkstationGui(player, clickedBlock, clickedPosition);
                    } else {
                        openVirtualBlockGui(player, clickedBlock, clickedPosition);
                    }
                }
            }
            return;
        }

        // Use the real Paper player for item-sensitive interactions. Do not
        // fall through to a fake block placement when the native action is denied.
        if (config.backendPlayerSessionsEnabled && config.backendPlayerInventoryAuthorityEnabled
                && !player.isSneaking() && NativeBlockUsePolicy.utility(clickedBlock.key().asString(), heldItemKey(player, packet.hand()))) {
            if (packet.hand() == PlayerHand.OFF && !NativeBlockUsePolicy.offHandUtility(
                    clickedBlock.key().asString(), heldItemKey(player, PlayerHand.MAIN),
                    heldItemKey(player, PlayerHand.OFF))) return;
            routeLocalNativeUse(player, packet, clickedPosition, clickedBlock, false);
            return;
        }

        if (!player.isSneaking() && isSimpleInteractableBlock(clickedBlock)) {
            if (!isWithinInteractionReach(player, clickedPosition)) {
                resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
                sendActionBar(player, Component.text("Mesh block interact denied: too far away"));
                return;
            }
            if (packet.hand() == PlayerHand.OFF) {
                // For doors/levers/buttons the vanilla client commonly sends an off-hand use after
                // the main-hand use. Paper would toggle the block twice if both were routed.
                return;
            }
            BlockVec canonicalInteractPosition = canonicalInteractPosition(clickedPosition, clickedBlock);
            // The raw use-on packet already has a unique, registered prediction
            // sequence. Do not discard distinct main-hand clicks by wall-clock time.
            routeMutation(
                    player,
                    BlockMutationRequest.INTERACT,
                    canonicalInteractPosition.blockX(),
                    canonicalInteractPosition.blockY(),
                    canonicalInteractPosition.blockZ(),
                    clickedBlock.key().asString(),
                    packet.sequence(),
                    packet.blockFace().name(),
                    player.getPosition().yaw(),
                    packet.cursorPositionX(),
                    packet.cursorPositionY(),
                    packet.cursorPositionZ(),
                    packet.insideBlock(),
                    false
            );
            return;
        }

        if (!canPlaceBlocks(player)) {
            resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
            sendActionBar(player, Component.text("Mesh block place denied: " + blockEditDenyReason(player)));
            return;
        }

        String heldKey = heldItemKey(player, packet.hand());
        if (config.backendPlayerSessionsEnabled && config.backendPlayerInventoryAuthorityEnabled
                && (NativeBlockUsePolicy.placement(heldKey)
                    || NativeBlockUsePolicy.sneakingPlacement(heldKey, blockFromHand(player, packet.hand()) != null,
                            player.isSneaking()))) {
            routeLocalNativeUse(player, packet, clickedPosition, clickedBlock, true);
            return;
        }

        PlacementBlock placementBlock = blockFromHand(player, packet.hand());
        BlockVec placePosition = placedBlockPosition(packet.blockPosition(), packet.blockFace(), clickedBlock);
        String paperShard = paperInventoryShard.apply(player.getUuid());
        if (config.backendPlayerSessionsEnabled
                && config.backendPlayerInventoryAuthorityEnabled && paperShard == null) {
            BlockVec predicted = placePosition;
            resendCurrentBlock(player, predicted.blockX(), predicted.blockY(), predicted.blockZ());
            sendActionBar(player, Component.text("Mesh Paper inventory still initializing"));
            return;
        }
        String targetShard = ownerShardId(playerDimensions.dimension(player),
                placePosition.blockX(), placePosition.blockZ());
        if (paperShard != null && !paperShard.equals(targetShard)) {
            // Until cross-shard inventory transactions are implemented, never
            // authorize remote placement using a stale Gateway shadow item.
            resendCurrentBlock(player, placePosition.blockX(), placePosition.blockY(), placePosition.blockZ());
            sendActionBar(player, Component.text("Mesh placement requires local Paper inventory authority"));
            return;
        }
        boolean paperOwnsInventory = paperShard != null;
        if (!paperOwnsInventory && (placementBlock == null || placementBlock.block().compare(Block.AIR))) {
            // Legacy fallback only: without a real Paper player, Gateway must
            // use its own inventory. An active Paper session NEVER trusts it.
            resendCurrentBlock(player, placePosition.blockX(), placePosition.blockY(), placePosition.blockZ());
            return;
        }

        // Paper decides the material from its actual live held stack, never
        // from the asynchronous Minestom shadow. A conservative solid block is
        // used solely for Gateway's collision precheck when that shadow is empty.
        Block block = placementBlock == null ? Block.STONE : placementBlock.block();
        PlacementValidation validation = validatePlacement(player, clickedPosition, placePosition, block);
        if (!validation.allowed()) {
            // The client may have predicted a placement. Restore the authoritative target block
            // immediately, just like a vanilla server does when a placement is illegal.
            resendCurrentBlock(player, placePosition.blockX(), placePosition.blockY(), placePosition.blockZ());
            if (validation.sendClickedBlock()) {
                resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
            }
            sendActionBar(player, Component.text("Mesh block place denied: " + validation.reason()));
            return;
        }

        String placementKey = placementBlock == null ? "minecraft:air" : placementBlock.materialKey();
        boolean complexPaperPlacement = isComplexPaperPlacement(placementKey);
        routeMutation(
                player,
                BlockMutationRequest.PLACE,
                placePosition.blockX(),
                placePosition.blockY(),
                placePosition.blockZ(),
                placementKey,
                packet.sequence(),
                packet.blockFace().name(),
                player.getPosition().yaw(),
                packet.cursorPositionX(),
                packet.cursorPositionY(),
                packet.cursorPositionZ(),
                packet.insideBlock(),
                !complexPaperPlacement && !paperOwnsInventory,
                packet.hand()
        );
    }


    private boolean handleThroughPortalPlacementPacket(Player player, ClientPlayerBlockPlacementPacket packet, BlockVec clickedPosition) {
        PortalPreviewManager.PortalInteractionTarget target = portalInteractionTarget(player, clickedPosition, packet.blockFace() == null ? null : packet.blockFace().name());
        if (target == null) {
            return false;
        }
        Block clickedBlock = ChunkSnapshotApplier.block(target.targetBlockKey());
        if (clickedBlock == null || clickedBlock.isAir()) {
            return false;
        }
        if (!isWithinInteractionReach(player, clickedPosition)) {
            resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
            sendActionBar(player, Component.text("Mesh through-portal use denied: too far away"));
            return true;
        }
        if (isMeshGuiOpeningBlock(clickedBlock)) {
            if (config.backendPlayerSessionsEnabled && config.backendPlayerInventoryAuthorityEnabled) {
                sendActionBar(player, Component.text("Mesh remote menu requires distributed inventory transactions"));
                return true;
            }
            if (packet.hand() == PlayerHand.OFF) {
                return true;
            }
            if (isDuplicateBlockInteraction(player, clickedPosition)) {
                return true;
            }
            if (isPaperBackedContainerBlock(clickedBlock)) {
                routeContainerOpen(player, target.targetDimension(), target.owner(), target.targetBlock(), packet.sequence(), true);
            } else if (isWorkstationGuiOpeningBlock(clickedBlock)) {
                openWorkstationGui(player, clickedBlock, target.targetDimension(), target.owner(), target.targetBlock(), true);
            } else {
                sendActionBar(player, Component.text("Mesh through-portal virtual GUI is not enabled yet"));
            }
            return true;
        }
        if (isSimpleInteractableBlock(clickedBlock)) {
            if (packet.hand() == PlayerHand.OFF) {
                return true;
            }
            if (isDuplicateBlockInteraction(player, clickedPosition)) {
                return true;
            }
            routeMutation(
                    player,
                    target.targetDimension(),
                    target.owner(),
                    BlockMutationRequest.INTERACT,
                    target.targetBlock().blockX(),
                    target.targetBlock().blockY(),
                    target.targetBlock().blockZ(),
                    clickedBlock.key().asString(),
                    packet.sequence(),
                    target.mappedBlockFace(),
                    target.mappedYaw(),
                    packet.cursorPositionX(),
                    packet.cursorPositionY(),
                    packet.cursorPositionZ(),
                    packet.insideBlock(),
                    false,
                    false,
                    null,
                    clickedPosition,
                    true);
            return true;
        }
        if (!canPlaceBlocks(player)) {
            resendCurrentBlock(player, clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ());
            sendActionBar(player, Component.text("Mesh through-portal place denied: " + blockEditDenyReason(player)));
            return true;
        }
        PlacementBlock placementBlock = blockFromHand(player, packet.hand());
        if (placementBlock == null || placementBlock.block().compare(Block.AIR)) {
            return true;
        }
        BlockFace targetFace = blockFaceFromName(target.mappedBlockFace(), packet.blockFace());
        BlockVec sourcePredictedPlace = placedBlockPosition(packet.blockPosition(), packet.blockFace(), clickedBlock);
        BlockVec targetPlacePosition = placedBlockPosition(target.targetBlock(), targetFace, clickedBlock);
        if (targetPlacePosition.blockY() < -64 || targetPlacePosition.blockY() > 319) {
            resendCurrentBlock(player, sourcePredictedPlace.blockX(), sourcePredictedPlace.blockY(), sourcePredictedPlace.blockZ());
            sendActionBar(player, Component.text("Mesh through-portal place denied: outside build height"));
            return true;
        }
        // The vanilla client may predict a local/source-side placement. Do not resend
        // source-world blocks here: that briefly exposes the portal frame/surface through
        // the preview. Instead, register the adjacent target placement coordinate and
        // repaint exact target-backed preview positions.
        if (portalPreviewManager != null) {
            portalPreviewManager.registerInteractionPreviewBlock(player, sourcePredictedPlace, targetPlacePosition, target.depth());
        }
        repaintThroughPortalInteractionBlock(player, clickedPosition, null, 0L);
        repaintThroughPortalInteractionBlock(player, sourcePredictedPlace, null, 0L);
        routeMutation(
                player,
                target.targetDimension(),
                target.owner(),
                BlockMutationRequest.PLACE,
                targetPlacePosition.blockX(),
                targetPlacePosition.blockY(),
                targetPlacePosition.blockZ(),
                placementBlock.materialKey(),
                packet.sequence(),
                target.mappedBlockFace(),
                target.mappedYaw(),
                packet.cursorPositionX(),
                packet.cursorPositionY(),
                packet.cursorPositionZ(),
                packet.insideBlock(),
                false,
                false,
                packet.hand(),
                sourcePredictedPlace,
                true);
        return true;
    }

    private boolean handleThroughPortalDiggingPacket(Player player, ClientPlayerDiggingPacket packet, Point sourcePos) {
        PortalPreviewManager.PortalInteractionTarget target = portalInteractionTarget(player, sourcePos.asBlockVec(), null);
        if (target == null) {
            return false;
        }
        Block current = ChunkSnapshotApplier.block(target.targetBlockKey());
        if (current == null || current.isAir()) {
            return false;
        }
        if (!isWithinInteractionReach(player, sourcePos.asBlockVec())) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            resendCurrentBlock(player, sourcePos.blockX(), sourcePos.blockY(), sourcePos.blockZ());
            sendActionBar(player, Component.text("Mesh through-portal break denied: too far away"));
            return true;
        }
        BreakPermission permission = breakPermission(player, current);
        if (!permission.allowed()) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            resendCurrentBlock(player, sourcePos.blockX(), sourcePos.blockY(), sourcePos.blockZ());
            sendActionBar(player, Component.text("Mesh through-portal break denied: " + permission.reason()));
            return true;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            if (packet.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING) {
                blockBreakSessionsByPlayer.remove(player.getUuid());
                repaintThroughPortalInteractionBlock(player, sourcePos.asBlockVec(), null, 0L);
                routeMutation(
                        player,
                        target.targetDimension(),
                        target.owner(),
                        BlockMutationRequest.BREAK,
                        target.targetBlock().blockX(),
                        target.targetBlock().blockY(),
                        target.targetBlock().blockZ(),
                        Block.AIR.key().asString(),
                        packet.sequence(),
                        null,
                        target.mappedYaw(),
                        0.5F,
                        0.5F,
                        0.5F,
                        false,
                        false,
                        false,
                        null,
                        sourcePos.asBlockVec(),
                        true);
            }
            return true;
        }
        if (packet.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING) {
            long requiredMillis = requiredBreakMillis(player, current);
            if (requiredMillis < 0L) {
                resendCurrentBlock(player, sourcePos.blockX(), sourcePos.blockY(), sourcePos.blockZ());
                sendActionBar(player, Component.text("Mesh through-portal break denied: unbreakable block"));
                return true;
            }
            blockBreakSessionsByPlayer.put(player.getUuid(), new BreakSession(
                    sourcePos.blockX(), sourcePos.blockY(), sourcePos.blockZ(), blockKey(current),
                    System.currentTimeMillis(), requiredMillis, player.getGameMode()));
            return true;
        }
        if (packet.status() == ClientPlayerDiggingPacket.Status.FINISHED_DIGGING) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            repaintThroughPortalInteractionBlock(player, sourcePos.asBlockVec(), null, 0L);
            routeMutation(
                    player,
                    target.targetDimension(),
                    target.owner(),
                    BlockMutationRequest.BREAK,
                    target.targetBlock().blockX(),
                    target.targetBlock().blockY(),
                    target.targetBlock().blockZ(),
                    Block.AIR.key().asString(),
                    packet.sequence(),
                    null,
                    target.mappedYaw(),
                    0.5F,
                    0.5F,
                    0.5F,
                    false,
                    false,
                    permission.dropItems(),
                    null,
                    sourcePos.asBlockVec(),
                    true);
            return true;
        }
        return true;
    }

    private PortalPreviewManager.PortalInteractionTarget portalInteractionTarget(Player player, BlockVec sourceBlock, String sourceFace) {
        PortalPreviewManager manager = portalPreviewManager;
        if (manager == null || player == null || sourceBlock == null) {
            return null;
        }
        return manager.interactionTargetFor(player, sourceBlock, sourceFace).orElse(null);
    }

    private BlockFace blockFaceFromName(String faceName, BlockFace fallback) {
        if (faceName == null || faceName.isBlank()) {
            return fallback == null ? defaultBlockFace() : fallback;
        }
        String normalized = faceName.trim().toUpperCase(Locale.ROOT);
        // Paper/Bukkit uses UP/DOWN while Minestom's BlockFace names the vertical faces
        // TOP/BOTTOM. Keep the wire/request string as UP/DOWN for Paper, but translate it
        // only for local Minestom placement-coordinate math.
        if (normalized.equals("UP")) {
            normalized = "TOP";
        } else if (normalized.equals("DOWN")) {
            normalized = "BOTTOM";
        }
        try {
            return BlockFace.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return fallback == null ? defaultBlockFace() : fallback;
        }
    }

    private BlockFace defaultBlockFace() {
        try {
            return BlockFace.valueOf("TOP");
        } catch (IllegalArgumentException ignored) {
            return BlockFace.NORTH;
        }
    }

    private String heldItemKey(Player player, PlayerHand hand) {
        ItemStack item = player.getEquipment(hand == PlayerHand.OFF ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND);
        return item == null || item.isAir() ? "" : item.material().key().asString();
    }

    private void routeLocalNativeUse(Player player, ClientPlayerBlockPlacementPacket packet,
                                     BlockVec clicked, Block clickedState, boolean placement) {
        String dimension = playerDimensions.dimension(player);
        BlockVec adjacent = clicked.relative(packet.blockFace());
        String active = paperInventoryShard.apply(player.getUuid());
        String clickedOwner = ownerShardId(dimension, clicked.blockX(), clicked.blockZ());
        String adjacentOwner = ownerShardId(dimension, adjacent.blockX(), adjacent.blockZ());
        if (!isWithinInteractionReach(player, clicked) || clickedState.isAir()
                || !NativeBlockUsePolicy.local(active, clickedOwner, adjacentOwner)) {
            resendCurrentBlock(player, clicked.blockX(), clicked.blockY(), clicked.blockZ());
            resendCurrentBlock(player, adjacent.blockX(), adjacent.blockY(), adjacent.blockZ());
            sendActionBar(player, Component.text("Mesh native block use requires local Paper authority"));
            return;
        }
        BlockVec capture = placement ? placedBlockPosition(clicked, packet.blockFace(), clickedState) : clicked;
        deferPrediction(player, packet.sequence());
        boolean sent = nativeBlockUseSender.send(player, clickedOwner, packet, accepted -> {
            if (!player.isOnline()) return;
            if (accepted) {
                reconcileNativeUse(player, dimension, clickedOwner, capture, clicked, adjacent, packet.sequence());
            } else {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (!player.isOnline()) return;
                    if (dimension.equals(playerDimensions.dimension(player))) {
                        resendCurrentBlock(player, clicked.blockX(), clicked.blockY(), clicked.blockZ());
                        resendCurrentBlock(player, adjacent.blockX(), adjacent.blockY(), adjacent.blockZ());
                    }
                    acknowledge(player, packet.sequence());
                });
            }
        });
        if (!sent) {
            resendCurrentBlock(player, clicked.blockX(), clicked.blockY(), clicked.blockZ());
            resendCurrentBlock(player, adjacent.blockX(), adjacent.blockY(), adjacent.blockZ());
            acknowledge(player, packet.sequence());
            sendActionBar(player, Component.text("Mesh native block use unavailable"));
        }
    }

    /** The vanilla ACK is a processing barrier, not a versioned state barrier. */
    private void reconcileNativeUse(Player player, String dimension, String shardId, BlockVec capture,
                                    BlockVec clicked, BlockVec adjacent, int clientSequence) {
        Runnable failed = () -> MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!player.isOnline()) return;
            if (dimension.equals(playerDimensions.dimension(player))) {
                resendCurrentBlock(player, clicked.blockX(), clicked.blockY(), clicked.blockZ());
                resendCurrentBlock(player, adjacent.blockX(), adjacent.blockY(), adjacent.blockZ());
            }
            acknowledge(player, clientSequence);
        });
        Runnable readback = () -> {
            if (!player.isOnline()) return;
            try {
                var route = directory.byId(dimension, shardId);
                if (route.isEmpty() || !shardId.equals(paperInventoryShard.apply(player.getUuid()))) {
                    failed.run();
                    return;
                }
                var request = new BlockMutationRequest(player.getUuid(), sequence.incrementAndGet(),
                        BlockMutationRequest.CAPTURE_NATIVE_STATE, dimension,
                        capture.blockX(), capture.blockY(), capture.blockZ(), "", "",
                        0f, 0f, 0f, 0f, false, false, false);
                var response = shardClient.mutateBlock(route.get(), request);
                PaperLiveBlockBridge bridge = doorInteractionBridge;
                if (!response.ok() || bridge == null || !bridge.reconcileMutation(shardId, dimension,
                        capture.blockX(), capture.blockY(), capture.blockZ(), response.authoritativeBlocks(),
                        player, () -> acknowledge(player, clientSequence))) {
                    failed.run();
                }
            } catch (Exception e) {
                System.err.printf("[gateway] native state readback failed player=%s shard=%s: %s%n",
                        player.getUsername(), shardId, e.getMessage());
                failed.run();
            }
        };
        try {
            submitOrderedMutation(player, readback, failed);
        } catch (RuntimeException e) {
            failed.run();
        }
    }

    private PlacementBlock blockFromHand(Player player, PlayerHand hand) {
        EquipmentSlot slot = hand == PlayerHand.OFF ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND;
        ItemStack item = player.getEquipment(slot);
        if (item == null || item.isAir()) return null;
        Material material = item.material();
        if (material == null || !material.isBlock()) return null;
        Block block = material.block();
        if (block == null) return null;
        // Use the item material namespace as the mesh block key. Some Minestom Block instances can
        // carry a default-state representation, while Paper's Material parser expects the material
        // key. This prevents valid blocks such as sand/gravel from falling back to stone on Paper.
        return new PlacementBlock(block, material.key().asString());
    }

    private BlockVec placedBlockPosition(Point clickedBlock, BlockFace face, Block clickedState) {
        // Vanilla places into replaceable blocks (grass, snow, water, etc.) instead of always using
        // the adjacent block. This matters for state-heavy blocks because Paper must receive the
        // same target coordinate the client predicted.
        BlockVec clicked = clickedBlock.asBlockVec();
        if (clickedState != null && isReplaceable(clickedState)) {
            return clicked;
        }
        return clicked.relative(face);
    }

    private PlacementValidation validatePlacement(Player player, BlockVec clickedPosition, BlockVec placePosition, Block blockToPlace) {
        int x = placePosition.blockX();
        int y = placePosition.blockY();
        int z = placePosition.blockZ();

        if (y < -64 || y > 319) {
            return PlacementValidation.deny("outside build height", false);
        }

        if (!isWithinInteractionReach(player, clickedPosition)) {
            return PlacementValidation.deny("too far away", true);
        }

        Block clicked = instanceFor(player).getBlock(clickedPosition.blockX(), clickedPosition.blockY(), clickedPosition.blockZ(), Condition.NONE);
        if (clicked.isAir()) {
            return PlacementValidation.deny("clicked block is air", true);
        }

        Block currentTarget = instanceFor(player).getBlock(x, y, z, Condition.NONE);
        if (!isReplaceable(currentTarget)) {
            return PlacementValidation.deny("target is occupied", false);
        }

        if (blockToPlace.isSolid() && intersectsPlayer(player, x, y, z)) {
            return PlacementValidation.deny("inside player", false);
        }

        return PlacementValidation.allow();
    }

    private boolean isWithinInteractionReach(Player player, BlockVec clickedPosition) {
        Pos position = player.getPosition();
        Point eye = position.add(0.0, player.getEyeHeight(), 0.0);
        double centerX = clickedPosition.blockX() + 0.5;
        double centerY = clickedPosition.blockY() + 0.5;
        double centerZ = clickedPosition.blockZ() + 0.5;
        // Creative reach is roughly 5 blocks. Use a small buffer because this compares to the block
        // center rather than the exact hit vector supplied by the client.
        return eye.distanceSquared(centerX, centerY, centerZ) <= 6.25 * 6.25;
    }

    private boolean isReplaceable(Block block) {
        if (block.isAir()) return true;
        String key = block.key().asString();
        return key.equals("minecraft:grass")
                || key.equals("minecraft:tall_grass")
                || key.equals("minecraft:fern")
                || key.equals("minecraft:large_fern")
                || key.equals("minecraft:snow")
                || key.equals("minecraft:water")
                || key.equals("minecraft:lava");
    }


    private boolean isMeshGuiOpeningBlock(Block block) {
        if (block == null || block.isAir()) return false;
        return isPaperBackedContainerBlock(block) || isWorkstationGuiOpeningBlock(block) || isVirtualGuiOpeningBlock(block);
    }

    private boolean isWorkstationGuiOpeningBlock(Block block) {
        return block != null && !block.isAir() && WorkstationDefinition.forBlockKey(block.key().asString()) != null;
    }

    private boolean isVirtualGuiOpeningBlock(Block block) {
        if (block == null || block.isAir()) return false;
        String key = block.key().asString();
        if (WorkstationDefinition.forBlockKey(key) != null) {
            return false;
        }
        if ("minecraft:lectern".equals(key)) {
            return lecternHasBook(block);
        }
        return virtualGuiTypeForBlockKey(key) != null;
    }

    private boolean lecternHasBook(Block block) {
        if (block == null) {
            return false;
        }
        String value = block.getProperty("has_book");
        return "true".equalsIgnoreCase(value) || "1".equals(value) || "yes".equalsIgnoreCase(value);
    }

    private boolean isPaperBackedContainerBlock(Block block) {
        if (block == null || block.isAir()) return false;
        String key = block.key().asString();
        return key.equals("minecraft:chest")
                || key.equals("minecraft:trapped_chest")
                || key.equals("minecraft:barrel")
                || key.endsWith("_shulker_box")
                || key.equals("minecraft:shulker_box")
                || key.equals("minecraft:furnace")
                || key.equals("minecraft:blast_furnace")
                || key.equals("minecraft:smoker")
                || key.equals("minecraft:brewing_stand")
                || key.equals("minecraft:ender_chest")
                || key.equals("minecraft:hopper")
                || key.equals("minecraft:dispenser")
                || key.equals("minecraft:dropper")
                || key.equals("minecraft:crafter");
    }

    private boolean isBedBlock(Block block) {
        return block != null && !block.isAir() && block.key() != null
                && block.key().asString().toLowerCase(Locale.ROOT).endsWith("_bed");
    }

    private String ownerShardId(int blockX, int blockZ) {
        return ownerShardId(playerDimensions.defaultDimension(), blockX, blockZ);
    }

    private String ownerShardId(String dimension, int blockX, int blockZ) {
        try {
            return directory.ownerForBlock(dimension, blockX, blockZ).shardId();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private boolean isSimpleInteractableBlock(Block block) {
        if (block == null || block.isAir()) return false;
        String key = block.key().asString();
        return key.endsWith("_door")
                || key.endsWith("_trapdoor")
                || key.endsWith("_fence_gate")
                || key.endsWith("_button")
                || key.equals("minecraft:lever");
    }

    private BlockVec canonicalInteractPosition(BlockVec clickedPosition, Block clickedBlock) {
        if (clickedBlock != null && clickedBlock.key().asString().endsWith("_door")) {
            String half = clickedBlock.getProperty("half");
            if ("upper".equalsIgnoreCase(half) || "top".equalsIgnoreCase(half)) {
                return new BlockVec(clickedPosition.blockX(), clickedPosition.blockY() - 1, clickedPosition.blockZ());
            }
        }
        return clickedPosition;
    }


    private boolean isComplexPaperPlacement(String materialKey) {
        if (materialKey == null) {
            return false;
        }
        // Multi-block and state-heavy blocks should not be client-optimistically placed by the
        // gateway. Paper must authoritatively build the final structure and stream back all affected
        // block-state deltas. Optimistically placing only the lower/default block is what caused
        // doors to render as top-only/bottom-only or flicker in non-north facings.
        return materialKey.endsWith("_door")
                || materialKey.endsWith("_bed")
                || materialKey.endsWith("_banner")
                || materialKey.endsWith("_wall_banner")
                || materialKey.endsWith("_stairs")
                || materialKey.endsWith("_slab")
                || materialKey.endsWith("_trapdoor")
                || materialKey.endsWith("_fence_gate")
                || materialKey.endsWith("_button")
                || materialKey.endsWith("_pressure_plate")
                || materialKey.endsWith("_sign")
                || materialKey.endsWith("_wall_sign")
                || materialKey.endsWith("_hanging_sign")
                || materialKey.endsWith("_wall_hanging_sign")
                || materialKey.endsWith("_log")
                || materialKey.endsWith("_wood")
                || materialKey.endsWith("_stem")
                || materialKey.endsWith("_hyphae")
                || materialKey.endsWith("_wall_torch")
                || materialKey.endsWith("_wall_fan")
                || materialKey.endsWith("_wall_head")
                || materialKey.endsWith("_wall_skull")
                || materialKey.endsWith("_rail")
                || materialKey.equals("minecraft:lever")
                || materialKey.equals("minecraft:chest")
                || materialKey.equals("minecraft:trapped_chest")
                || materialKey.equals("minecraft:barrel")
                || materialKey.equals("minecraft:torch")
                || materialKey.equals("minecraft:lantern")
                || materialKey.equals("minecraft:chain")
                || materialKey.equals("minecraft:end_rod")
                || materialKey.equals("minecraft:lightning_rod")
                || materialKey.equals("minecraft:ladder")
                || materialKey.equals("minecraft:vine");
    }

    private boolean intersectsPlayer(Player player, int blockX, int blockY, int blockZ) {
        Pos position = player.getPosition();
        double halfWidth = player.getBoundingBox().width() / 2.0;
        double halfDepth = player.getBoundingBox().depth() / 2.0;
        double minX = position.x() - halfWidth;
        double maxX = position.x() + halfWidth;
        double minY = position.y();
        double maxY = position.y() + player.getBoundingBox().height();
        double minZ = position.z() - halfDepth;
        double maxZ = position.z() + halfDepth;

        return minX < blockX + 1.0 && maxX > blockX
                && minY < blockY + 1.0 && maxY > blockY
                && minZ < blockZ + 1.0 && maxZ > blockZ;
    }


    private boolean isDuplicateBlockInteraction(Player player, BlockVec clickedPosition) {
        long now = System.currentTimeMillis();
        String key = player.getUuid() + ":" + clickedPosition.blockX() + ":" + clickedPosition.blockY() + ":" + clickedPosition.blockZ();
        Long previous = recentBlockInteractions.put(key, now);
        // Small opportunistic cleanup so this map cannot grow forever on long sessions.
        recentBlockInteractions.entrySet().removeIf(entry -> now - entry.getValue() > 5_000L);
        long window = Math.max(150L, config == null ? 350L : config.blockInteractionDedupMillis);
        return previous != null && now - previous <= window;
    }

    private static float playerYaw(Player player) {
        return player == null ? 0.0F : player.getPosition().yaw();
    }

    private boolean validateBreak(Player player, Point pos) {
        if (pos.blockY() < -64 || pos.blockY() > 319) {
            sendActionBar(player, Component.text("Mesh block break denied: outside build height"));
            return false;
        }
        if (!isWithinInteractionReach(player, pos.asBlockVec())) {
            sendActionBar(player, Component.text("Mesh block break denied: too far away"));
            return false;
        }
        Block current = instanceFor(player).getBlock(pos.blockX(), pos.blockY(), pos.blockZ(), Condition.NONE);
        if (current.isAir()) {
            return false;
        }
        return true;
    }

    private void handleDiggingPacket(Player player, ClientPlayerDiggingPacket packet) {
        if (player == null || packet == null) {
            return;
        }
        Point pos = packet.blockPosition();
        if (packet.status() == ClientPlayerDiggingPacket.Status.CANCELLED_DIGGING) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
            return;
        }

        if (handleThroughPortalDiggingPacket(player, packet, pos)) {
            return;
        }

        if (!validateBreak(player, pos)) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
            return;
        }

        Block current = instanceFor(player).getBlock(pos.blockX(), pos.blockY(), pos.blockZ(), Condition.NONE);
        BreakPermission permission = breakPermission(player, current);
        if (!permission.allowed()) {
            blockBreakSessionsByPlayer.remove(player.getUuid());
            resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
            sendActionBar(player, Component.text("Mesh block break denied: " + permission.reason()));
            return;
        }

        GameMode mode = player.getGameMode();
        if (mode == GameMode.CREATIVE) {
            if (packet.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING) {
                blockBreakSessionsByPlayer.remove(player.getUuid());
                routeBreakMutation(player, pos, packet.sequence(), false, true);
            }
            return;
        }

        if (packet.status() == ClientPlayerDiggingPacket.Status.STARTED_DIGGING) {
            long requiredMillis = requiredBreakMillis(player, current);
            if (requiredMillis < 0L) {
                resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
                sendActionBar(player, Component.text("Mesh block break denied: unbreakable block"));
                return;
            }
            blockBreakSessionsByPlayer.put(player.getUuid(), new BreakSession(
                    pos.blockX(), pos.blockY(), pos.blockZ(), blockKey(current),
                    System.currentTimeMillis(), requiredMillis, mode));
            return;
        }

        if (packet.status() == ClientPlayerDiggingPacket.Status.FINISHED_DIGGING) {
            long requiredMillis = requiredBreakMillis(player, current);
            if (requiredMillis < 0L) {
                blockBreakSessionsByPlayer.remove(player.getUuid());
                resendCurrentBlock(player, pos.blockX(), pos.blockY(), pos.blockZ());
                sendActionBar(player, Component.text("Mesh block break denied: unbreakable block"));
                return;
            }

            // For survival/adventure, the gateway no longer breaks on STARTED_DIGGING.
            // A normal client only sends FINISHED_DIGGING after its own vanilla break progress
            // reaches complete. Treat that packet as the authoritative user intent and route
            // the Paper break instead of second-guessing fast blocks with wall-clock timing.
            // This fixes false "still mining" rejects for dirt, sand, grass, etc. while still
            // requiring actual hold-to-mine behavior from the normal client path.
            blockBreakSessionsByPlayer.remove(player.getUuid());
            routeBreakMutation(player, pos, packet.sequence(), permission.dropItems(), true);
        }
    }

    private void routeBreakMutation(Player player, Point pos, int clientSequence, boolean dropItems, boolean optimisticClientMutation) {
        routeMutation(
                player,
                BlockMutationRequest.BREAK,
                pos.blockX(),
                pos.blockY(),
                pos.blockZ(),
                Block.AIR.key().asString(),
                clientSequence,
                null,
                playerYaw(player),
                0.5F,
                0.5F,
                0.5F,
                false,
                optimisticClientMutation,
                dropItems,
                null
        );
    }

    private BreakPermission breakPermission(Player player, Block current) {
        if (player == null || player.getGameMode() == null) {
            return BreakPermission.allow(true);
        }
        return switch (player.getGameMode()) {
            case SPECTATOR -> BreakPermission.deny("spectator mode");
            case CREATIVE -> BreakPermission.allow(false);
            case SURVIVAL -> BreakPermission.allow(true);
            case ADVENTURE -> canDestroyInAdventure(player, current)
                    ? BreakPermission.allow(true)
                    : BreakPermission.deny("adventure mode requires matching CanDestroy/CanBreak item data");
        };
    }

    private long requiredBreakMillis(Player player, Block block) {
        double hardness = blockHardness(block);
        if (hardness < 0.0D) {
            return -1L;
        }
        if (hardness <= 0.0D) {
            return 50L;
        }
        double speed = Math.max(0.2D, toolSpeed(playerMainHand(player), block));
        long millis = Math.round((hardness * 1500.0D) / speed);
        return Math.max(150L, Math.min(30_000L, millis));
    }

    private double blockHardness(Block block) {
        if (block == null || block.isAir()) {
            return 0.0D;
        }
        Object direct = invokeNoArg(block, "hardness");
        if (direct instanceof Number n) {
            return n.doubleValue();
        }
        Object getDirect = invokeNoArg(block, "getHardness");
        if (getDirect instanceof Number n) {
            return n.doubleValue();
        }
        Object registry = invokeNoArg(block, "registry");
        Object regHardness = invokeNoArg(registry, "hardness");
        if (regHardness instanceof Number n) {
            return n.doubleValue();
        }
        Object regGetHardness = invokeNoArg(registry, "getHardness");
        if (regGetHardness instanceof Number n) {
            return n.doubleValue();
        }
        String key = blockKey(block);
        if (key.contains("bedrock") || key.contains("barrier") || key.contains("end_portal") || key.contains("command_block")) {
            return -1.0D;
        }
        if (key.contains("obsidian")) return 50.0D;
        if (key.contains("deepslate")) return 3.0D;
        if (key.contains("stone") || key.contains("ore") || key.contains("bricks") || key.contains("concrete")) return 1.5D;
        if (key.contains("log") || key.contains("wood") || key.contains("planks") || key.contains("chest") || key.contains("barrel")) return 2.0D;
        if (key.contains("dirt") || key.contains("sand") || key.contains("gravel") || key.contains("clay") || key.contains("snow")) return 0.6D;
        if (key.contains("leaves") || key.contains("wool") || key.contains("hay_block")) return 0.2D;
        return 1.0D;
    }

    private double toolSpeed(ItemStack tool, Block block) {
        if (tool == null || tool.isAir() || tool.material() == null || block == null) {
            return 1.0D;
        }
        String itemKey = tool.material().key().asString().toLowerCase(Locale.ROOT);
        String blockKey = blockKey(block);
        String toolKind = toolKind(itemKey);
        if (toolKind == null || !isPreferredToolForBlock(toolKind, blockKey)) {
            return 1.0D;
        }
        if (itemKey.contains("golden_")) return 12.0D;
        if (itemKey.contains("netherite_")) return 9.0D;
        if (itemKey.contains("diamond_")) return 8.0D;
        if (itemKey.contains("iron_")) return 6.0D;
        if (itemKey.contains("stone_")) return 4.0D;
        if (itemKey.contains("wooden_")) return 2.0D;
        return 1.0D;
    }

    private String toolKind(String itemKey) {
        if (itemKey == null) return null;
        if (itemKey.endsWith("_pickaxe")) return "pickaxe";
        if (itemKey.endsWith("_axe")) return "axe";
        if (itemKey.endsWith("_shovel")) return "shovel";
        if (itemKey.endsWith("_hoe")) return "hoe";
        if (itemKey.endsWith("_sword")) return "sword";
        if (itemKey.endsWith("shears")) return "shears";
        return null;
    }

    private boolean isPreferredToolForBlock(String toolKind, String blockKey) {
        if (toolKind == null || blockKey == null) return false;
        return switch (toolKind) {
            case "pickaxe" -> blockKey.contains("stone") || blockKey.contains("ore") || blockKey.contains("deepslate")
                    || blockKey.contains("bricks") || blockKey.contains("concrete") || blockKey.contains("terracotta")
                    || blockKey.contains("sandstone") || blockKey.contains("netherrack") || blockKey.contains("basalt")
                    || blockKey.contains("obsidian") || blockKey.contains("anvil") || blockKey.contains("furnace")
                    || blockKey.contains("hopper") || blockKey.contains("dispenser") || blockKey.contains("dropper");
            case "axe" -> blockKey.contains("log") || blockKey.contains("wood") || blockKey.contains("planks")
                    || blockKey.contains("chest") || blockKey.contains("barrel") || blockKey.contains("bookshelf")
                    || blockKey.contains("crafting_table") || blockKey.contains("door") || blockKey.contains("trapdoor")
                    || blockKey.contains("fence") || blockKey.contains("sign");
            case "shovel" -> blockKey.contains("dirt") || blockKey.contains("grass_block") || blockKey.contains("sand")
                    || blockKey.contains("gravel") || blockKey.contains("clay") || blockKey.contains("snow")
                    || blockKey.contains("soul_sand") || blockKey.contains("soul_soil") || blockKey.contains("mud");
            case "hoe" -> blockKey.contains("leaves") || blockKey.contains("hay_block") || blockKey.contains("moss")
                    || blockKey.contains("sculk") || blockKey.contains("sponge") || blockKey.contains("wart_block");
            case "shears" -> blockKey.contains("leaves") || blockKey.contains("wool") || blockKey.contains("vine")
                    || blockKey.contains("cobweb");
            case "sword" -> blockKey.contains("cobweb") || blockKey.contains("bamboo");
            default -> false;
        };
    }

    private boolean canDestroyInAdventure(Player player, Block block) {
        ItemStack tool = playerMainHand(player);
        if (tool == null || tool.isAir()) {
            return false;
        }
        Object component = itemComponent(tool, "CAN_BREAK", "CAN_DESTROY");
        if (component == null) {
            return false;
        }
        String key = blockKey(block);
        String text = component.toString().toLowerCase(Locale.ROOT);
        if (text.contains(key) || text.contains(key.replace("minecraft:", ""))) {
            return true;
        }
        return adventureTagAllows(text, key);
    }

    private boolean adventureTagAllows(String componentText, String blockKey) {
        if (componentText == null || blockKey == null) return false;
        if (componentText.contains("mineable/pickaxe") && isPreferredToolForBlock("pickaxe", blockKey)) return true;
        if (componentText.contains("mineable/axe") && isPreferredToolForBlock("axe", blockKey)) return true;
        if (componentText.contains("mineable/shovel") && isPreferredToolForBlock("shovel", blockKey)) return true;
        if (componentText.contains("mineable/hoe") && isPreferredToolForBlock("hoe", blockKey)) return true;
        if (componentText.contains("minecraft:logs") && (blockKey.contains("log") || blockKey.contains("wood"))) return true;
        if (componentText.contains("minecraft:planks") && blockKey.contains("planks")) return true;
        if (componentText.contains("minecraft:wool") && blockKey.contains("wool")) return true;
        return false;
    }

    private Object itemComponent(ItemStack stack, String... fieldNames) {
        if (stack == null || fieldNames == null) {
            return null;
        }
        try {
            Class<?> componentsClass = Class.forName("net.minestom.server.component.DataComponents");
            for (String fieldName : fieldNames) {
                try {
                    Field field = componentsClass.getField(fieldName);
                    Object componentKey = field.get(null);
                    Object value = invokeItemStackGet(stack, componentKey);
                    if (value != null) {
                        return value;
                    }
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Object invokeItemStackGet(ItemStack stack, Object componentKey) {
        if (stack == null || componentKey == null) {
            return null;
        }
        for (Method method : stack.getClass().getMethods()) {
            if (!"get".equals(method.getName()) || method.getParameterCount() != 1) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(stack, componentKey);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }


    private ItemStack playerMainHand(Player player) {
        if (player == null) {
            return ItemStack.AIR;
        }
        try {
            return player.getEquipment(EquipmentSlot.MAIN_HAND);
        } catch (Throwable ignored) {
            return ItemStack.AIR;
        }
    }

    private String blockKey(Block block) {
        if (block == null || block.key() == null) {
            return "minecraft:air";
        }
        return block.key().asString().toLowerCase(Locale.ROOT);
    }


    private record PlacementBlock(Block block, String materialKey) {}

    private record BreakSession(int blockX, int blockY, int blockZ, String blockKey, long startedAtMillis, long requiredMillis, GameMode gameMode) {
        boolean matches(Point point, Block current) {
            return point != null
                    && point.blockX() == blockX
                    && point.blockY() == blockY
                    && point.blockZ() == blockZ
                    && blockKey.equals(current == null || current.key() == null
                            ? "minecraft:air"
                            : current.key().asString().toLowerCase(Locale.ROOT));
        }
    }

    private record BreakPermission(boolean allowed, boolean dropItems, String reason) {
        static BreakPermission allow(boolean dropItems) {
            return new BreakPermission(true, dropItems, "");
        }

        static BreakPermission deny(String reason) {
            return new BreakPermission(false, false, reason == null || reason.isBlank() ? "not allowed" : reason);
        }
    }

    private record DropMotion(double x, double y, double z, double velocityX, double velocityY, double velocityZ) {}

    private record PlacementValidation(boolean allowed, String reason, boolean sendClickedBlock) {
    public static PlacementValidation allow() {
            return new PlacementValidation(true, "", false);
        }

    public static PlacementValidation deny(String reason, boolean sendClickedBlock) {
            return new PlacementValidation(false, reason, sendClickedBlock);
        }
    }


    private void routeContainerOpen(Player player, BlockVec position, int clientSequence) {
        String dimension = playerDimensions.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, position.blockX(), position.blockZ());
        routeContainerOpen(player, dimension, owner, position, clientSequence, false);
    }

    private void routeContainerOpen(Player player, String dimension, ShardRoute owner, BlockVec position, int clientSequence, boolean throughPortal) {
        // A virtual menu cannot transfer items atomically into a real Paper
        // player's inventory. Never reopen that unsafe path on a failed native use.
        if (config.backendPlayerSessionsEnabled && config.backendPlayerInventoryAuthorityEnabled) {
            sendActionBar(player, Component.text("Mesh remote container requires distributed inventory transactions"));
            return;
        }
        if (healthMonitor.isUnavailable(owner.shardId())) {
            sendActionBar(player, Component.text("Mesh container open denied: shard " + owner.shardId() + " is " + healthMonitor.stateName(owner.shardId())));
            if (!throughPortal) {
                resendCurrentBlock(player, position.blockX(), position.blockY(), position.blockZ());
            }
            return;
        }

        BlockEntityRequest request = new BlockEntityRequest(
                player.getUuid(),
                sequence.incrementAndGet(),
                dimension,
                position.blockX(),
                position.blockY(),
                position.blockZ()
        );

        executor.submit(() -> {
            try {
                BlockEntityResponse response = shardClient.blockEntity(owner, request);
                if (!response.ok() || response.snapshot() == null || !response.snapshot().hasContainerContents()) {
                    sendActionBar(player, Component.text("Mesh container open rejected by " + owner.shardId() + ": " + response.message()));
                    return;
                }
                if (!BlockEntityContainerSlots.isPlayerScopedContainer(response.snapshot().type())) {
                    blockEntityStore.upsert(response.snapshot());
                }
                instance.scheduleNextTick(inst -> openContainerInventory(player, response.snapshot()));
            } catch (Exception e) {
                System.err.printf("[gateway] container open route to %s failed at %d,%d,%d: %s%n",
                        owner.shardId(), position.blockX(), position.blockY(), position.blockZ(), e.getMessage());
                // An old snapshot is not a safe writable inventory.
                sendActionBar(player, Component.text("Mesh container open failed: " + owner.shardId()));
            }
        });
    }

    public void handleInventoryPreClick(InventoryPreClickEvent event) {
        WorkstationSession workstationSession = workstationSessionFor(event.getInventory(), event.getPlayer());
        if (workstationSession != null) {
            handleWorkstationPreClick(event, workstationSession);
            return;
        }
        if (isVirtualGuiEvent(event.getInventory(), event.getPlayer())) {
            event.setCancelled(true);
            sendActionBar(event.getPlayer(), Component.text("Mesh visual GUI shell is read-only in this pass"));
            return;
        }

        ContainerSession session = containerSessionFor(event.getInventory(), event.getPlayer());
        if (session == null || !session.playerId.equals(event.getPlayer().getUuid())) {
            return;
        }

        BlockEntitySnapshot latest = blockEntityStore.get(session.dimension, session.position.blockX(), session.position.blockY(), session.position.blockZ());
        if (latest != null
                && latest.hasContainerContents()
                && latest.shardId().equals(session.shardId)
                && isNewerContainerSnapshot(latest, session)) {
            // A different gateway session already committed a newer state, but this client's
            // click arrived before Minestom had refreshed its open window. Cancel the click before
            // it can create a ghost item in the player's local inventory, then show the current
            // Paper-authoritative contents.
            event.setCancelled(true);
            instance.scheduleNextTick(inst -> {
                if (containerSessionsByInventory.get(session.inventory) == session) {
                    applyContainerSnapshotToSession(session, latest, "pre-click-stale-refresh");
                }
            });
            sendActionBar(event.getPlayer(), Component.text("Mesh container refreshed"));
            return;
        }

        if (tryToggleCrafterSlotState(event, session)) {
            return;
        }

        if (tryCancelCrafterDisabledSlotEdit(event, session)) {
            return;
        }

        if (tryCancelBrewingStandInvalidSlotEdit(event, session)) {
            return;
        }

        if (tryCancelOutputSlotWrite(event, session)) {
            return;
        }

        ContainerShiftTransactionHandler.Result shiftResult = shiftTransactionHandler.tryHandle(event, session);
        if (shiftResult.handled()) {
            if (!shiftResult.changed()) {
                refreshPlayerAndContainer(event.getPlayer(), session);
                return;
            }
            if (markLocalContainerDirtyIfChanged(session)) {
                shareLocalContainerPreview(session, "deterministic-shift-preview");
                requestContainerSync(session, "deterministic-shift-click");
            }
            return;
        }

        capturePendingInventoryDrop(event, session);
    }

    public void handleInventoryClick(InventoryClickEvent event) {
        WorkstationSession workstationSession = workstationSessionFor(event.getInventory(), event.getPlayer());
        if (workstationSession != null) {
            handleWorkstationClick(event.getPlayer(), workstationSession);
            return;
        }
        if (isVirtualGuiEvent(event.getInventory(), event.getPlayer())) {
            return;
        }

        ContainerSession session = containerSessionFor(event.getInventory(), event.getPlayer());
        if (session == null) {
            return;
        }
        if (!session.playerId.equals(event.getPlayer().getUuid())) {
            return;
        }
        routePendingInventoryDrop(event.getPlayer(), session);

        // Let Minestom apply the vanilla click locally first, then snapshot the top container
        // inventory and make Paper authoritative for that resulting slot state. This avoids
        // re-implementing shift-click/drag/drop rules inside the mesh protocol. The sync path
        // coalesces rapid clicks so shift-click bursts do not race each other with stale base
        // revisions. A click that does not change the top inventory is not written back, which
        // prevents passive viewers/old windows from re-saving an unchanged snapshot on close.
        instance.scheduleNextTick(inst -> {
            if (containerSessionsByPlayer.get(session.playerId) == session) {
                if (!markLocalContainerDirtyIfChanged(session)) {
                    return;
                }
                shareLocalContainerPreview(session, "inventory-click-preview");
                requestContainerSync(session, "inventory-click");
            }
        });
    }

    public void handleInventoryClose(InventoryCloseEvent event) {
        WorkstationSession workstationSession = workstationSessionFor(event.getInventory(), event.getPlayer());
        if (workstationSession != null) {
            unregisterWorkstationSession(workstationSession);
            return;
        }
        if (isVirtualGuiEvent(event.getInventory(), event.getPlayer())) {
            unregisterVirtualGui(event.getPlayer(), event.getInventory());
            return;
        }

        ContainerSession session = containerSessionFor(event.getInventory(), event.getPlayer());
        if (session == null) {
            return;
        }
        if (!session.playerId.equals(event.getPlayer().getUuid())) {
            return;
        }
        session.closed = true;
        unregisterContainerSession(session);
        markLocalContainerDirtyIfChanged(session);
        requestContainerSync(session, "inventory-close");
    }

    public void playerLeft(Player player) {
        if (player == null) {
            return;
        }
        predictions.remove(player);
        mutationTails.remove(player);
        blockBreakSessionsByPlayer.remove(player.getUuid());
        unregisterVirtualGui(player, virtualGuiByPlayer.get(player.getUuid()));
        WorkstationSession workstationSession = workstationSessionsByPlayer.remove(player.getUuid());
        if (workstationSession != null) {
            unregisterWorkstationSession(workstationSession);
        }
        ContainerSession session = containerSessionsByPlayer.remove(player.getUuid());
        if (session != null) {
            session.closed = true;
            unregisterContainerSession(session);
            requestContainerSync(session, "player-disconnect");
        }
    }

    private void openContainerInventory(Player player, BlockEntitySnapshot snapshot) {
        AnimatedContainerInventory inventory = new AnimatedContainerInventory(inventoryTypeForSnapshot(snapshot), inventoryTitle(snapshot));
        refreshInventoryContents(inventory, snapshot);

        unregisterVirtualGui(player, virtualGuiByPlayer.get(player.getUuid()));
        WorkstationSession previousWorkstation = workstationSessionsByPlayer.remove(player.getUuid());
        if (previousWorkstation != null) {
            unregisterWorkstationSession(previousWorkstation);
        }
        ContainerSession previous = containerSessionsByPlayer.remove(player.getUuid());
        if (previous != null) {
            unregisterContainerSession(previous);
        }

        ContainerSession session = new ContainerSession(
                player.getUuid(),
                new BlockVec(snapshot.blockX(), snapshot.blockY(), snapshot.blockZ()),
                snapshot.shardId(),
                snapshot.dimension(),
                inventory,
                Math.max(0, snapshot.inventorySize()),
                snapshot.updatedAtMillis(),
                snapshot.revision(),
                snapshot,
                contentHash(snapshot));
        registerContainerSession(session);

        player.openInventory(inventory);
        refreshClientOnlyDisplaySlots(player, session, snapshot);
        guiAnimationApplier.apply(inventory, snapshot);
        sendActionBar(player, Component.text("Mesh container opened via " + snapshot.shardId()));
    }


    private void openWorkstationGui(Player player, Block clickedBlock, BlockVec position) {
        String dimension = playerDimensions.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, position.blockX(), position.blockZ());
        openWorkstationGui(player, clickedBlock, dimension, owner, position, false);
    }

    private void openWorkstationGui(Player player, Block clickedBlock, String dimension, ShardRoute owner, BlockVec position, boolean throughPortal) {
        String key = clickedBlock == null ? "" : clickedBlock.key().asString();
        WorkstationDefinition definition = WorkstationDefinition.forBlockKey(key);
        if (definition == null) {
            if (throughPortal) {
                sendActionBar(player, Component.text("Mesh through-portal workstation denied: unsupported block"));
            } else {
                openVirtualBlockGui(player, clickedBlock, position);
            }
            return;
        }
        if (healthMonitor.isUnavailable(owner.shardId())) {
            sendActionBar(player, Component.text("Mesh workstation open denied: shard " + owner.shardId() + " is " + healthMonitor.stateName(owner.shardId())));
            if (!throughPortal) {
                resendCurrentBlock(player, position.blockX(), position.blockY(), position.blockZ());
            }
            return;
        }

        unregisterVirtualGui(player, virtualGuiByPlayer.get(player.getUuid()));
        WorkstationSession previousWorkstation = workstationSessionsByPlayer.remove(player.getUuid());
        if (previousWorkstation != null) {
            unregisterWorkstationSession(previousWorkstation);
        }
        ContainerSession previousContainer = containerSessionsByPlayer.remove(player.getUuid());
        if (previousContainer != null) {
            previousContainer.closed = true;
            unregisterContainerSession(previousContainer);
            requestContainerSync(previousContainer, "workstation-replaced-container");
        }

        Inventory inventory = GatewayWorkstationInventories.create(definition);
        WorkstationSession session = new WorkstationSession(
                player.getUuid(),
                position,
                owner.shardId(),
                dimension,
                key,
                definition,
                inventory);
        registerWorkstationSession(session);
        player.openInventory(inventory);
        requestWorkstationEvaluate(player, session, "open");
        sendActionBar(player, Component.text("Mesh workstation opened via " + owner.shardId()));
    }

    private void handleWorkstationPreClick(InventoryPreClickEvent event, WorkstationSession session) {
        if (event == null || session == null || event.getPlayer() == null || !session.playerId.equals(event.getPlayer().getUuid())) {
            return;
        }
        int slot = event.getSlot();
        if (slot < 0) {
            return;
        }
        boolean topSlot = event.getInventory() == session.inventory && slot < session.inventory.getSize();
        if (!topSlot) {
            WorkstationShiftTransactionHandler.Result shiftResult = workstationShiftTransactionHandler.tryHandle(event, session);
            if (shiftResult.handled()) {
                afterWorkstationShiftClick(event.getPlayer(), session, shiftResult.changed());
                return;
            }
            if (session.definition == WorkstationDefinition.BEACON
                    && ContainerShiftTransactionHandler.isShiftClick(event.getClick())
                    && !isBeaconPaymentItem(event.getClickedItem())) {
                event.setCancelled(true);
                sendActionBar(event.getPlayer(), Component.text("Mesh beacon rejected: invalid payment item"));
            }
            return;
        }
        if (session.definition == WorkstationDefinition.BEACON
                && session.definition.isInputSlot(slot)
                && !isBeaconPaymentSlotClickAllowed(event)) {
            event.setCancelled(true);
            sendActionBar(event.getPlayer(), Component.text("Mesh beacon rejected: invalid payment item"));
            refreshWorkstation(session);
            return;
        }
        if (session.definition.isResultSlot(slot)) {
            event.setCancelled(true);
            ItemStack result = session.inventory.getItemStack(slot);
            if (ItemStackTransfer.isEmptyItem(result)) {
                refreshWorkstation(session);
                return;
            }
            session.pendingTakeToCursor = !ContainerShiftTransactionHandler.isShiftClick(event.getClick());
            requestWorkstationTakeResult(event.getPlayer(), session);
            return;
        }
        WorkstationShiftTransactionHandler.Result shiftResult = workstationShiftTransactionHandler.tryHandle(event, session);
        if (shiftResult.handled()) {
            afterWorkstationShiftClick(event.getPlayer(), session, shiftResult.changed());
            return;
        }
        if (!session.definition.isInputSlot(slot)) {
            event.setCancelled(true);
            refreshWorkstation(session);
        }
    }

    private void afterWorkstationShiftClick(Player player, WorkstationSession session, boolean changed) {
        if (player != null) {
            player.getInventory().update(player);
        }
        if (session == null || session.inventory == null) {
            return;
        }
        session.inventory.update();
        if (!changed) {
            refreshWorkstation(session);
            return;
        }
        requestWorkstationEvaluate(player, session, "deterministic-shift-click");
    }

    private boolean isBeaconPaymentSlotClickAllowed(InventoryPreClickEvent event) {
        if (event == null || event.getPlayer() == null) {
            return false;
        }
        ItemStack cursor = event.getPlayer().getInventory().getCursorItem();
        ItemStack clicked = event.getClickedItem();

        // Taking an item back out of the beacon payment slot is always legal.
        if (ItemStackTransfer.isEmptyItem(cursor)) {
            return true;
        }

        // Placing or swapping an item into the payment slot must match vanilla. Minestom's
        // local BeaconInventory is intentionally not trusted here because ServerMesh owns the
        // Paper-authoritative payment/confirm path.
        if (!isBeaconPaymentItem(cursor)) {
            return false;
        }

        // If the slot already holds a non-payment item from an older build/local prediction,
        // do not let a stack/swap keep that invalid item in the beacon slot.
        return ItemStackTransfer.isEmptyItem(clicked) || isBeaconPaymentItem(clicked);
    }

    private boolean isBeaconPaymentItem(ItemStack stack) {
        if (ItemStackTransfer.isEmptyItem(stack) || stack.material() == null) {
            return false;
        }
        return BEACON_PAYMENT_ITEMS.contains(stack.material().key().asString().toLowerCase(Locale.ROOT));
    }

    private void handleWorkstationClick(Player player, WorkstationSession session) {
        if (player == null || session == null || !session.playerId.equals(player.getUuid())) {
            return;
        }
        instance.scheduleNextTick(inst -> {
            if (workstationSessionsByPlayer.get(session.playerId) == session && !session.closed) {
                if (session.definition != null && session.definition.isAnvilFamily()) {
                    // Minestom can leave a local/stale anvil result visible until Paper replies.
                    // Clear the preview immediately, then let Paper put back only a valid
                    // vanilla-compatible result. This makes incompatible enchanted books reject
                    // during preview instead of only after the player clicks the stale result.
                    clearWorkstationResultSlots(session);
                }
                requestWorkstationEvaluate(player, session, "input-click");
            }
        });
    }

    private boolean handleWorkstationButtonPacket(Player player, ClientClickWindowButtonPacket packet) {
        if (player == null || packet == null) {
            return false;
        }
        WorkstationSession session = workstationSessionsByPlayer.get(player.getUuid());
        if (session == null || session.closed || session.inventory == null) {
            return false;
        }
        int packetWindowId = packet.windowId();
        if (!matchesWorkstationWindow(session, packetWindowId)) {
            return false;
        }
        int buttonId = packet.buttonId();
        if (session.definition == WorkstationDefinition.STONECUTTER) {
            String expectedRecipeKey = stonecutterRecipeBridge.recipeKeyForButton(session, buttonId);
            String recipeKey = stonecutterRecipeBridge.selectOption(player, session, buttonId);
            stonecutterDebug("button packet player=%s window=%d sessionWindow=%d button=%d options=%d expected=%s selected=%s result=%s %s",
                    player.getUuid(),
                    packetWindowId,
                    session.inventory == null ? -1 : session.inventory.getWindowId(),
                    buttonId,
                    session.recipeOptions == null ? 0 : session.recipeOptions.size(),
                    expectedRecipeKey,
                    recipeKey,
                    session.inventory == null || session.inventory.getSize() <= 1 ? "n/a" : describeGatewayStack(session.inventory.getItemStack(1)),
                    describeWorkstationSession(session));
            if (recipeKey == null || recipeKey.isBlank()) {
                refreshWorkstation(session);
                return true;
            }
            // Stonecutter recipe selection is menu state, not a Paper mutation. The selected
            // recipe key is sent to Paper when the player takes the result, where the shard
            // authoritatively consumes one input and returns the taken stack. Re-send the local
            // preview next tick too, because Minestom's own local special-menu handler can run
            // after PlayerPacketEvent unless the packet is cancelled by the caller.
            instance.scheduleNextTick(inst -> {
                if (workstationSessionsByPlayer.get(session.playerId) == session && !session.closed) {
                    String reapplied = stonecutterRecipeBridge.reapplySelection(player, session);
                    stonecutterDebug("reapply selection player=%s selected=%s result=%s %s",
                            player.getUuid(),
                            reapplied,
                            session.inventory == null || session.inventory.getSize() <= 1 ? "n/a" : describeGatewayStack(session.inventory.getItemStack(1)),
                            describeWorkstationSession(session));
                }
            });
            return true;
        }
        if (session.definition == WorkstationDefinition.ENCHANTING_TABLE) {
            if (buttonId < 0 || buttonId > 2) {
                refreshWorkstation(session);
                return true;
            }
            session.selectedRecipeKey = "enchant:" + buttonId;
            session.actionData = WorkstationDataCodec.putInt(session.actionData, "button", buttonId);
            requestWorkstationTakeResult(player, session);
            return true;
        }
        if (session.definition == WorkstationDefinition.LOOM) {
            session.selectedRecipeKey = "loom:" + buttonId;
            session.actionData = WorkstationDataCodec.putInt(session.actionData, "button", buttonId);
            requestWorkstationEvaluate(player, session, "loom-select");
            return true;
        }
        return false;
    }

    private boolean handleSpecialWorkstationPacket(Player player, ClientPacket packet) {
        if (player == null || packet == null) {
            return false;
        }
        String simpleName = packet.getClass().getSimpleName();
        if ("ClientNameItemPacket".equals(simpleName)) {
            return handleAnvilNamePacket(player, packet);
        }
        if ("ClientSetBeaconEffectPacket".equals(simpleName)) {
            return handleBeaconEffectPacket(player, packet);
        }
        return false;
    }

    private boolean isBeaconEffectPacket(ClientPacket packet) {
        return packet != null && "ClientSetBeaconEffectPacket".equals(packet.getClass().getSimpleName());
    }

    private boolean handleAnvilNamePacket(Player player, ClientPacket packet) {
        WorkstationSession session = workstationSessionsByPlayer.get(player.getUuid());
        if (session == null || session.closed || !session.definition.isAnvilFamily()) {
            return false;
        }
        updateAnvilRenameText(player, session, reflectString(packet, "itemName"), "anvil-rename-packet");
        return true;
    }

    private boolean handleBeaconEffectPacket(Player player, ClientPacket packet) {
        WorkstationSession session = player == null ? null : workstationSessionsByPlayer.get(player.getUuid());
        if (session == null || session.closed || session.definition != WorkstationDefinition.BEACON) {
            beaconDebug("packet ignored no active beacon session player=%s packet=%s session=%s",
                    player == null ? null : player.getUuid(),
                    packet == null ? null : packet.getClass().getName(),
                    describeWorkstationSession(session));
            return false;
        }

        BeaconPacketEffect primarySelection = decodeBeaconPacketEffect(packet, "primaryEffect");
        BeaconPacketEffect secondarySelection = decodeBeaconPacketEffect(packet, "secondaryEffect");
        String primary = primarySelection.effectKey();
        String secondary = secondarySelection.effectKey();
        ItemStack paymentSlot = session.inventory == null || session.inventory.getSize() <= 0
                ? ItemStack.AIR
                : session.inventory.getItemStack(0);
        beaconDebug("packet captured %s primaryDecoded=%s secondaryDecoded=%s paymentSlot=%s",
                describeWorkstationSession(session), primarySelection.describe(), secondarySelection.describe(),
                describeGatewayStack(paymentSlot));

        session.actionData = WorkstationDataCodec.put(session.actionData, "primary", primary);
        session.actionData = WorkstationDataCodec.put(session.actionData, "secondary", secondary);
        beaconDebug("packet actionData updated actionData=%s", session.actionData);
        applyLocalBeaconSelection(session, primary, secondary);
        reapplyBeaconSelection(player, session, "packet-post-listener");
        session.pendingTakeToCursor = false;
        requestBeaconConfirm(player, session);
        return true;
    }

    public void handleAnvilInputEvent(Object event) {
        if (event == null) {
            return;
        }
        Player player = reflectPlayer(event, "getPlayer");
        if (player == null) {
            return;
        }
        Object inventory = reflectObject(event, "getInventory");
        WorkstationSession session = workstationSessionFor(inventory, player);
        if (session == null || session.closed || !session.definition.isAnvilFamily()) {
            return;
        }
        updateAnvilRenameText(player, session, reflectString(event, "getInput"), "anvil-input-event");
    }

    private boolean matchesWorkstationWindow(WorkstationSession session, int packetWindowId) {
        if (session == null || session.inventory == null) {
            return false;
        }
        int actual = session.inventory.getWindowId();
        if (actual == packetWindowId || (actual & 0xFF) == packetWindowId) {
            return true;
        }
        // Some Minestom/protocol combinations expose the open-window id differently
        // around special container-button packets. If this player has exactly one active
        // workstation session, prefer handling the menu action rather than dropping the
        // vanilla button intent; ordinary inventory clicks still use slot events.
        return packetWindowId >= 0 && workstationSessionsByPlayer.get(session.playerId) == session;
    }

    private void updateAnvilRenameText(Player player, WorkstationSession session, String itemName, String reason) {
        if (session == null || session.closed || !session.definition.isAnvilFamily()) {
            return;
        }
        if (itemName == null) {
            itemName = "";
        }
        if (itemName.length() > 50) {
            itemName = itemName.substring(0, 50);
        }
        session.anvilRenameText = itemName;
        session.actionData = WorkstationDataCodec.put(session.actionData, "rename", itemName);
        requestWorkstationEvaluate(player, session, reason == null || reason.isBlank() ? "anvil-rename" : reason);
    }

    private String reflectString(Object target, String method) {
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object reflectObject(Object target, String method) {
        try {
            return target == null ? null : target.getClass().getMethod(method).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Player reflectPlayer(Object target, String method) {
        Object value = reflectObject(target, method);
        return value instanceof Player player ? player : null;
    }

    private record BeaconPacketEffect(String method,
                                      String rawValue,
                                      String valueClass,
                                      String reflectedKey,
                                      Integer registryId,
                                      String effectKey,
                                      String source) {
        String describe() {
            return "method=" + method
                    + ",raw=" + rawValue
                    + ",class=" + valueClass
                    + ",key=" + reflectedKey
                    + ",id=" + registryId
                    + ",effect=" + effectKey
                    + ",source=" + source;
        }
    }

    private BeaconPacketEffect decodeBeaconPacketEffect(Object target, String method) {
        Object raw = invokeNoArg(target, method);
        String rawValue = raw == null ? null : String.valueOf(raw);
        Object value = unwrapOptional(raw);
        String valueClass = value == null ? null : value.getClass().getName();
        String reflectedKey = reflectEffectKeyFromValue(value);
        Integer registryId = reflectEffectRegistryId(value, reflectedKey, rawValue);
        ResolvedBeaconEffect resolved = resolveBeaconEffectFromPacketValue(valueClass, reflectedKey, registryId);
        return new BeaconPacketEffect(method, rawValue, valueClass, reflectedKey, registryId, resolved.key(), resolved.source());
    }

    private record ResolvedBeaconEffect(String key, String source) {
    }

    private Object invokeNoArg(Object target, String method) {
        if (target == null || method == null || method.isBlank()) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(method);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object unwrapOptional(Object value) {
        if (value instanceof java.util.Optional<?> optional) {
            return optional.orElse(null);
        }
        return value;
    }

    private String reflectEffectKey(Object target, String method) {
        Object value = unwrapOptional(invokeNoArg(target, method));
        return reflectEffectKeyFromValue(value);
    }

    private String reflectEffectKeyFromValue(Object effect) {
        if (effect == null) {
            return null;
        }
        try {
            Object key = effect.getClass().getMethod("key").invoke(effect);
            try {
                Object asString = key == null ? null : key.getClass().getMethod("asString").invoke(key);
                if (asString != null) {
                    return normalizeMinecraftKey(String.valueOf(asString));
                }
            } catch (Throwable ignored) {
            }
            if (key != null) {
                return normalizeMinecraftKey(String.valueOf(key));
            }
        } catch (Throwable ignored) {
        }
        try {
            Object namespace = effect.getClass().getMethod("namespace").invoke(effect);
            if (namespace != null) {
                return normalizeMinecraftKey(String.valueOf(namespace));
            }
        } catch (Throwable ignored) {
        }
        try {
            Object name = effect.getClass().getMethod("name").invoke(effect);
            if (name != null) {
                return normalizeMinecraftKey(String.valueOf(name));
            }
        } catch (Throwable ignored) {
        }
        return normalizeMinecraftKey(String.valueOf(effect));
    }

    private Integer reflectEffectRegistryId(Object effect, String reflectedKey, String rawValue) {
        if (effect == null) {
            return null;
        }
        for (String methodName : new String[]{"id", "getId", "protocolId", "getProtocolId", "networkId", "getNetworkId", "registryId", "getRegistryId"}) {
            Integer value = reflectIntegerNoArg(effect, methodName);
            if (value != null) {
                return value;
            }
        }
        if (effect instanceof Enum<?> enumValue) {
            return enumValue.ordinal();
        }
        Integer fieldValue = reflectNamedIntegerField(effect, "id", "protocolId", "networkId", "registryId");
        if (fieldValue != null) {
            return fieldValue;
        }
        Integer parsed = parseIdFromText(rawValue);
        if (parsed != null) {
            return parsed;
        }
        return potionRegistryIdFallback(reflectedKey);
    }

    private Integer reflectIntegerNoArg(Object target, String methodName) {
        try {
            Object value = target.getClass().getMethod(methodName).invoke(target);
            if (value instanceof Number number) {
                return number.intValue();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Integer reflectNamedIntegerField(Object target, String... names) {
        if (target == null || names == null) {
            return null;
        }
        Class<?> type = target.getClass();
        while (type != null && type != Object.class) {
            for (String name : names) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value instanceof Number number) {
                        return number.intValue();
                    }
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        return null;
    }

    private Integer parseIdFromText(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (String marker : new String[]{"protocolid=", "networkid=", "registryid=", "id="}) {
            int idx = lower.indexOf(marker);
            if (idx < 0) {
                continue;
            }
            int start = idx + marker.length();
            int end = start;
            while (end < lower.length() && (Character.isDigit(lower.charAt(end)) || lower.charAt(end) == '-')) {
                end++;
            }
            if (end > start) {
                try {
                    return Integer.parseInt(lower.substring(start, end));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    private ResolvedBeaconEffect resolveBeaconEffectFromPacketValue(String valueClass, String reflectedKey, Integer registryId) {
        if (registryId != null) {
            String byId = beaconEffectKeyByVanillaId(registryId);
            if (byId != null) {
                return new ResolvedBeaconEffect(byId, "vanilla-effect-id");
            }
        }

        String normalized = normalizeBeaconPotionOrEffectKey(reflectedKey);
        boolean looksLikePotionType = valueClass != null && valueClass.toLowerCase(Locale.ROOT).contains("potiontype");
        if (looksLikePotionType) {
            String byPotionRegistryKey = beaconEffectKeyFromMisdecodedPotionTypeKey(normalized);
            if (byPotionRegistryKey != null) {
                return new ResolvedBeaconEffect(byPotionRegistryKey, "misdecoded-potion-type-key");
            }
            return new ResolvedBeaconEffect(null, "unmapped-potion-type");
        }

        if (isBeaconMenuEffectKey(normalized)) {
            return new ResolvedBeaconEffect(normalized, "effect-key");
        }

        String byPotionName = beaconEffectKeyFromPotionName(normalized);
        if (byPotionName != null) {
            return new ResolvedBeaconEffect(byPotionName, "potion-name-alias");
        }
        return new ResolvedBeaconEffect(null, "unmapped");
    }

    private boolean isBeaconMenuEffectKey(String key) {
        String normalized = normalizeMinecraftKey(key);
        if (normalized == null) {
            return false;
        }
        return switch (normalized) {
            case "minecraft:speed", "minecraft:haste", "minecraft:resistance", "minecraft:jump_boost", "minecraft:strength", "minecraft:regeneration" -> true;
            default -> false;
        };
    }

    private String beaconEffectKeyByVanillaId(int id) {
        return switch (id) {
            case 1 -> "minecraft:speed";
            case 3 -> "minecraft:haste";
            case 5 -> "minecraft:strength";
            case 8 -> "minecraft:jump_boost";
            case 10 -> "minecraft:regeneration";
            case 11 -> "minecraft:resistance";
            default -> null;
        };
    }

    private String beaconEffectKeyFromPotionName(String key) {
        String normalized = normalizeMinecraftKey(key);
        if (normalized == null) {
            return null;
        }
        return switch (normalized) {
            case "minecraft:swiftness", "minecraft:long_swiftness", "minecraft:strong_swiftness" -> "minecraft:speed";
            case "minecraft:leaping", "minecraft:long_leaping", "minecraft:strong_leaping" -> "minecraft:jump_boost";
            case "minecraft:strength", "minecraft:long_strength", "minecraft:strong_strength" -> "minecraft:strength";
            case "minecraft:regeneration", "minecraft:long_regeneration", "minecraft:strong_regeneration" -> "minecraft:regeneration";
            default -> null;
        };
    }

    private String beaconEffectKeyFromMisdecodedPotionTypeKey(String key) {
        String normalized = normalizeMinecraftKey(key);
        if (normalized == null) {
            return null;
        }
        return switch (normalized) {
            // If Minestom decodes the mob-effect network id through PotionType.NETWORK_TYPE,
            // the selected beacon effect appears as the potion occupying the same registry id.
            // Example from trace logging: beacon haste id 3 became PotionType minecraft:thick.
            case "minecraft:water" -> "minecraft:speed";
            case "minecraft:thick" -> "minecraft:haste";
            case "minecraft:night_vision" -> "minecraft:strength";
            case "minecraft:long_invisibility" -> "minecraft:jump_boost";
            case "minecraft:long_leaping" -> "minecraft:regeneration";
            case "minecraft:strong_leaping" -> "minecraft:resistance";
            default -> null;
        };
    }

    private Integer potionRegistryIdFallback(String key) {
        String normalized = normalizeMinecraftKey(key);
        if (normalized == null) {
            return null;
        }
        return switch (normalized) {
            case "minecraft:water" -> 1;
            case "minecraft:thick" -> 3;
            case "minecraft:night_vision" -> 5;
            case "minecraft:long_invisibility" -> 8;
            case "minecraft:long_leaping" -> 10;
            case "minecraft:strong_leaping" -> 11;
            default -> null;
        };
    }

    private String normalizeMinecraftKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int minecraft = normalized.indexOf("minecraft:");
        if (minecraft >= 0) {
            normalized = normalized.substring(minecraft);
        }
        int end = firstTerminatorIndex(normalized);
        if (end > 0) {
            normalized = normalized.substring(0, end);
        }
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }

    private int firstTerminatorIndex(String value) {
        if (value == null) {
            return -1;
        }
        int best = -1;
        for (char terminator : new char[]{']', '}', ')', ',', ' '}) {
            int idx = value.indexOf(terminator);
            if (idx > 0 && (best < 0 || idx < best)) {
                best = idx;
            }
        }
        return best;
    }

    private String normalizeBeaconPotionOrEffectKey(String key) {
        String normalized = normalizeMinecraftKey(key);
        if (normalized == null) {
            return null;
        }
        String effect = beaconEffectKeyFromPotionName(normalized);
        return effect == null ? normalized : effect;
    }

    private void requestWorkstationEvaluate(Player player, WorkstationSession session, String reason) {
        requestWorkstationAction(player, session, WorkstationActionRequest.ACTION_EVALUATE, reason);
    }

    private void requestWorkstationTakeResult(Player player, WorkstationSession session) {
        requestWorkstationAction(player, session, WorkstationActionRequest.ACTION_TAKE_RESULT, "take-result");
    }

    private void requestBeaconConfirm(Player player, WorkstationSession session) {
        requestWorkstationAction(player, session, WorkstationActionRequest.ACTION_BEACON_CONFIRM, "beacon-confirm");
    }

    private boolean isCommitWorkstationAction(String action) {
        return WorkstationActionRequest.ACTION_TAKE_RESULT.equals(action)
                || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action);
    }

    private void queueWorkstationAction(WorkstationSession session, String action, String reason) {
        if (session == null) {
            return;
        }
        String normalizedAction = action == null || action.isBlank()
                ? WorkstationActionRequest.ACTION_EVALUATE
                : action;
        // Commit actions are stronger than a plain evaluate because they carry user intent
        // (enchant button, beacon confirmation, output take). Do not downgrade them into a
        // refresh if the player clicked while an earlier evaluate is still in flight.
        if (isCommitWorkstationAction(normalizedAction)
                || session.queuedAction == null
                || !isCommitWorkstationAction(session.queuedAction)) {
            session.queuedAction = normalizedAction;
            session.queuedReason = reason == null || reason.isBlank() ? "queued-workstation-action" : reason;
        }
        session.refreshQueued = true;
    }

    private void requestWorkstationAction(Player player, WorkstationSession session, String action, String reason) {
        if (player == null || session == null || session.closed) {
            return;
        }
        synchronized (session) {
            if (session.inFlight) {
                queueWorkstationAction(session, action, reason);
                if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
                    beaconDebug("request queued action=%s reason=%s %s", action, reason, describeWorkstationSession(session));
                }
                return;
            }
            session.inFlight = true;
            session.queuedAction = null;
            session.queuedReason = null;
            session.refreshQueued = false;
        }
        long requestSequence = sequence.incrementAndGet();
        List<BlockEntityItemSnapshot> inputItems = workstationSnapshotCodec.inputItems(session);
        String actionData = workstationActionData(session, player);
        WorkstationActionRequest request = new WorkstationActionRequest(
                session.playerId,
                requestSequence,
                session.dimension,
                session.position.blockX(),
                session.position.blockY(),
                session.position.blockZ(),
                session.blockType,
                action,
                session.selectedRecipeKey,
                inputItems,
                reason,
                actionData);
        ShardRoute owner = directory.ownerForBlock(session.dimension, session.position.blockX(), session.position.blockZ());
        if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
            beaconDebug("request build seq=%d owner=%s endpoint=%s action=%s reason=%s selected=%s data=%s items=%s %s",
                    requestSequence, owner.shardId(), owner.endpoint(), action, reason, session.selectedRecipeKey, actionData,
                    describeSnapshotItems(inputItems), describeWorkstationSession(session));
        }
        executor.submit(() -> {
            try {
                if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
                    beaconDebug("dispatch start seq=%d owner=%s endpoint=%s action=%s",
                            requestSequence, owner.shardId(), owner.endpoint(), action);
                }
                WorkstationActionResponse response = shardClient.workstationAction(owner, request);
                if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
                    beaconDebug("dispatch response seq=%d ok=%s message=%s taken=%s snapshot=%s",
                            requestSequence, response == null ? null : response.ok(),
                            response == null ? null : response.message(),
                            response == null ? null : response.takenItem(),
                            response == null ? null : describeWorkstationSnapshot(response.snapshot()));
                }
                instance.scheduleNextTick(inst -> applyWorkstationActionResponse(player, session, action, response));
            } catch (Exception e) {
                System.err.printf("[gateway] workstation %s route to %s failed at %d,%d,%d: %s%n",
                        action, owner.shardId(), session.position.blockX(), session.position.blockY(), session.position.blockZ(), e.getMessage());
                if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
                    beaconDebug("dispatch failed seq=%d owner=%s endpoint=%s action=%s error=%s",
                            requestSequence, owner.shardId(), owner.endpoint(), action, e.toString());
                }
                instance.scheduleNextTick(inst -> {
                    synchronized (session) {
                        session.inFlight = false;
                    }
                    refreshWorkstation(session);
                    sendActionBar(player, Component.text("Mesh workstation failed: " + owner.shardId()));
                });
            }
        });
    }


    private String workstationActionData(WorkstationSession session, Player player) {
        String data = session == null ? null : session.actionData;
        if (player == null) {
            return data;
        }
        try {
            GameMode gameMode = player.getGameMode();
            if (gameMode != null) {
                String mode = gameMode.name().toLowerCase(Locale.ROOT);
                data = WorkstationDataCodec.put(data, "gateway_gamemode", mode);
                data = WorkstationDataCodec.putInt(data, "gateway_creative", gameMode == GameMode.CREATIVE ? 1 : 0);
            }
        } catch (Throwable ignored) {
            // Game mode is advisory workstation context. Missing it should not break
            // Paper-authoritative item/result handling.
        }
        return data;
    }

    private void clearWorkstationResultSlots(WorkstationSession session) {
        if (session == null || session.inventory == null || session.definition == null) {
            return;
        }
        for (int slot : session.definition.resultSlots()) {
            if (slot >= 0 && slot < session.inventory.getSize()) {
                session.inventory.setItemStack(slot, ItemStack.AIR);
            }
        }
        session.inventory.update();
    }

    private void applyLocalBeaconSelection(WorkstationSession session, String primary, String secondary) {
        if (session == null || !(session.inventory instanceof GatewayBeaconInventory beaconInventory)) {
            return;
        }
        int tier = session.lastSnapshot == null ? 0 : WorkstationDataCodec.getInt(session.lastSnapshot.guiData(), "beacon_tier", 0);
        beaconDebug("apply local selection tier=%d primary=%s secondary=%s primaryId=%d secondaryId=%d %s",
                tier, primary, secondary, beaconEffectId(primary), beaconEffectId(secondary), describeWorkstationSession(session));
        beaconInventory.applyBeaconState(tier, primary, secondary, beaconEffectId(primary), beaconEffectId(secondary));
    }

    private void reapplyBeaconSelection(Player player, WorkstationSession session, String reason) {
        if (player == null || session == null || session.closed || session.definition != WorkstationDefinition.BEACON) {
            return;
        }
        String primary = WorkstationDataCodec.get(session.actionData, "primary");
        String secondary = WorkstationDataCodec.get(session.actionData, "secondary");
        if (primary == null || primary.isBlank()) {
            return;
        }
        String normalizedPrimary = normalizeBeaconPotionOrEffectKey(primary);
        String normalizedSecondary = normalizeBeaconPotionOrEffectKey(secondary);
        applyLocalBeaconSelection(session, normalizedPrimary, normalizedSecondary);
        instance.scheduleNextTick(inst -> {
            if (workstationSessionsByPlayer.get(session.playerId) == session && !session.closed) {
                applyLocalBeaconSelection(session, normalizedPrimary, normalizedSecondary);
            }
        });
    }

    private int beaconEffectId(String key) {
        String normalized = normalizeBeaconPotionOrEffectKey(key);
        if (normalized == null) {
            return -1;
        }
        return switch (normalized) {
            case "minecraft:speed" -> 1;
            case "minecraft:slowness" -> 2;
            case "minecraft:haste" -> 3;
            case "minecraft:mining_fatigue" -> 4;
            case "minecraft:strength" -> 5;
            case "minecraft:instant_health" -> 6;
            case "minecraft:instant_damage" -> 7;
            case "minecraft:jump_boost" -> 8;
            case "minecraft:nausea" -> 9;
            case "minecraft:regeneration" -> 10;
            case "minecraft:resistance" -> 11;
            default -> -1;
        };
    }

    private void applyWorkstationActionResponse(Player player, WorkstationSession session, String action, WorkstationActionResponse response) {
        if (player == null || session == null || session.closed || workstationSessionsByPlayer.get(session.playerId) != session) {
            return;
        }
        synchronized (session) {
            session.inFlight = false;
        }
        if (isBeaconSession(session) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action)) {
            beaconDebug("apply response action=%s ok=%s message=%s snapshot=%s %s",
                    action, response == null ? null : response.ok(),
                    response == null ? null : response.message(),
                    response == null ? null : describeWorkstationSnapshot(response.snapshot()),
                    describeWorkstationSession(session));
        }
        if (response == null || !response.ok()) {
            // Beacon confirm is fail-closed. If Paper rejected the selected effect,
            // apply the returned authoritative snapshot immediately instead of allowing
            // Minestom's local beacon menu to keep a consumed payment slot. This is
            // intentionally scoped to beacon so the working anvil/enchant paths keep
            // their current local-menu behavior.
            if (session.definition == WorkstationDefinition.BEACON && response != null && response.snapshot() != null) {
                workstationSnapshotCodec.applySnapshot(session, response.snapshot(), true);
                applyWorkstationDisplayState(player, session, response.snapshot());
            } else {
                refreshWorkstation(session);
            }
            if (response != null && response.message() != null && !response.message().isBlank()) {
                sendActionBar(player, Component.text("Mesh workstation rejected: " + response.message()));
            }
            return;
        }
        String queuedAction;
        String queuedReason;
        boolean hasQueuedAction;
        synchronized (session) {
            queuedAction = session.queuedAction;
            queuedReason = session.queuedReason;
            hasQueuedAction = queuedAction != null || session.refreshQueued;
        }

        WorkstationSnapshot snapshot = response.snapshot();
        boolean staleEvaluateWithQueuedAction = hasQueuedAction && WorkstationActionRequest.ACTION_EVALUATE.equals(action);
        if (snapshot != null && !staleEvaluateWithQueuedAction) {
            workstationSnapshotCodec.applySnapshot(session, snapshot, shouldApplyWorkstationInputSlots(action, session));
            applyWorkstationDisplayState(player, session, snapshot);
            if (session.definition == WorkstationDefinition.BEACON) {
                reapplyBeaconSelection(player, session, "post-response");
            }
        }
        if (WorkstationActionRequest.ACTION_TAKE_RESULT.equals(action) && response.takenItem() != null) {
            ItemStack taken = workstationSnapshotCodec.itemStackFor(response.takenItem());
            if (!ItemStackTransfer.isEmptyItem(taken)) {
                giveWorkstationResult(player, session, taken);
            }
        }
        if (WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action) && session.definition == WorkstationDefinition.BEACON) {
            applyBeaconEffectsToGatewayPlayer(player, session, snapshot);
        }
        synchronized (session) {
            session.queuedAction = null;
            session.queuedReason = null;
            session.refreshQueued = false;
        }
        if (hasQueuedAction && !session.closed) {
            String nextAction = queuedAction == null ? WorkstationActionRequest.ACTION_EVALUATE : queuedAction;
            String nextReason = queuedReason == null || queuedReason.isBlank() ? "queued-workstation-action" : queuedReason;
            requestWorkstationAction(player, session, nextAction, nextReason);
        }
    }

    private boolean shouldApplyWorkstationInputSlots(String action, WorkstationSession session) {
        if (session == null || session.definition == null) {
            return true;
        }
        if (!WorkstationActionRequest.ACTION_EVALUATE.equals(action)) {
            return true;
        }
        // Evaluate responses are previews. Re-applying input slots during preview is what
        // makes special vanilla menus fight the client: anvil rename text snaps back to
        // the original item name, enchantment/loom/beacon button state can be reset, and
        // fast clicks can be overwritten by an older Paper preview. The local Minestom
        // inventory already contains the player's latest input slots; Paper only needs to
        // update preview/result slots and GUI properties until an explicit commit action.
        return switch (session.definition) {
            case BEACON, ENCHANTING_TABLE, ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL, LOOM -> false;
            default -> true;
        };
    }

    private void applyBeaconEffectsToGatewayPlayer(Player player, WorkstationSession session, WorkstationSnapshot snapshot) {
        if (player == null || session == null || session.definition != WorkstationDefinition.BEACON) {
            return;
        }
        int tier = snapshot == null ? 0 : WorkstationDataCodec.getInt(snapshot.guiData(), "beacon_tier", 0);
        if (tier <= 0) {
            return;
        }
        String primaryKey = WorkstationDataCodec.get(session.actionData, "primary");
        String secondaryKey = WorkstationDataCodec.get(session.actionData, "secondary");
        PotionEffect primary = minestomPotionEffect(primaryKey);
        PotionEffect secondary = minestomPotionEffect(secondaryKey);
        if (primary == null) {
            return;
        }
        int flags = Potion.AMBIENT_FLAG | Potion.PARTICLES_FLAG | Potion.ICON_FLAG;
        int primaryAmplifier = tier >= 4 && secondary != null && samePotionEffect(primary, secondary) ? 1 : 0;
        try {
            player.addEffect(new Potion(primary, primaryAmplifier, 180, flags));
            if (tier >= 4 && secondary != null && !samePotionEffect(primary, secondary)) {
                player.addEffect(new Potion(secondary, 0, 180, flags));
            }
        } catch (Throwable ignored) {
            // Gateway effect support is best-effort until player state is fully Paper-backed.
            // The Paper beacon state is still authoritative and already persisted by the shard.
        }
    }

    private PotionEffect minestomPotionEffect(String key) {
        String normalized = normalizeBeaconPotionOrEffectKey(key);
        if (normalized == null) {
            return null;
        }
        String[] candidates = switch (normalized) {
            case "minecraft:haste" -> new String[]{"minecraft:haste", "minecraft:fast_digging", "haste", "fast_digging"};
            case "minecraft:strength" -> new String[]{"minecraft:strength", "minecraft:increase_damage", "strength", "increase_damage"};
            case "minecraft:jump_boost" -> new String[]{"minecraft:jump_boost", "minecraft:jump", "jump_boost", "jump"};
            case "minecraft:resistance" -> new String[]{"minecraft:resistance", "minecraft:damage_resistance", "resistance", "damage_resistance"};
            case "minecraft:speed" -> new String[]{"minecraft:speed", "speed"};
            case "minecraft:regeneration" -> new String[]{"minecraft:regeneration", "regeneration"};
            default -> new String[]{normalized, normalized.substring(normalized.indexOf(':') + 1)};
        };
        for (String candidate : candidates) {
            try {
                PotionEffect effect = PotionEffect.fromKey(candidate);
                if (effect != null) {
                    return effect;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private boolean samePotionEffect(PotionEffect first, PotionEffect second) {
        if (first == null || second == null) {
            return false;
        }
        try {
            return first.key().asString().equals(second.key().asString());
        } catch (Throwable ignored) {
            return first.equals(second);
        }
    }

    private void applyWorkstationDisplayState(Player player, WorkstationSession session, WorkstationSnapshot snapshot) {
        if (player == null || session == null || snapshot == null) {
            return;
        }
        workstationGuiPropertyBridge.apply(session, snapshot);
        if (session.definition == WorkstationDefinition.STONECUTTER) {
            stonecutterRecipeBridge.apply(player, session, snapshot);
        }
    }

    private void giveWorkstationResult(Player player, WorkstationSession session, ItemStack taken) {
        if (player == null || ItemStackTransfer.isEmptyItem(taken)) {
            return;
        }
        if (session != null && session.pendingTakeToCursor) {
            ItemStack cursor = player.getInventory().getCursorItem();
            if (ItemStackTransfer.isEmptyItem(cursor)) {
                player.getInventory().setCursorItem(taken);
                return;
            }
            if (ItemStackTransfer.canStack(cursor, taken)) {
                int merge = Math.min(taken.amount(), ItemStackTransfer.stackRoom(cursor));
                if (merge > 0) {
                    player.getInventory().setCursorItem(ItemStackTransfer.incrementItem(cursor, merge));
                    taken = ItemStackTransfer.decrementItem(taken, merge);
                    if (ItemStackTransfer.isEmptyItem(taken)) {
                        return;
                    }
                }
            }
        }
        ItemMoveResult moved = ItemStackTransfer.insertIntoPlayerInventory(player, taken, GatewayInventorySlots.playerMainThenHotbarSlots());
        if (moved.movedAmount() < taken.amount()) {
            ItemStack remainder = ItemStackTransfer.decrementItem(taken, moved.movedAmount());
            if (!ItemStackTransfer.isEmptyItem(remainder)) {
                player.dropItem(remainder);
            }
        }
    }

    private void refreshWorkstation(WorkstationSession session) {
        if (session == null || session.inventory == null) {
            return;
        }
        if (session.lastSnapshot != null) {
            workstationSnapshotCodec.applySnapshot(session, session.lastSnapshot);
        } else {
            session.inventory.update();
        }
    }

    private void registerWorkstationSession(WorkstationSession session) {
        if (session == null) {
            return;
        }
        workstationSessionsByInventory.put(session.inventory, session);
        workstationSessionsByPlayer.put(session.playerId, session);
    }

    private void unregisterWorkstationSession(WorkstationSession session) {
        if (session == null) {
            return;
        }
        session.closed = true;
        workstationSessionsByInventory.remove(session.inventory);
        workstationSessionsByPlayer.remove(session.playerId, session);
    }

    private WorkstationSession workstationSessionFor(Object inventory, Player player) {
        WorkstationSession session = inventory == null ? null : workstationSessionsByInventory.get(inventory);
        if (session != null) {
            return session;
        }
        return player == null ? null : workstationSessionsByPlayer.get(player.getUuid());
    }


    private void openVirtualBlockGui(Player player, Block clickedBlock, BlockVec position) {
        String key = clickedBlock == null ? "" : clickedBlock.key().asString();
        InventoryType type = virtualGuiTypeForBlockKey(key);
        if (type == null) {
            sendActionBar(player, Component.text("Mesh GUI bridge not available for " + key));
            return;
        }

        unregisterVirtualGui(player, virtualGuiByPlayer.get(player.getUuid()));
        WorkstationSession previousWorkstation = workstationSessionsByPlayer.remove(player.getUuid());
        if (previousWorkstation != null) {
            unregisterWorkstationSession(previousWorkstation);
        }
        ContainerSession previous = containerSessionsByPlayer.remove(player.getUuid());
        if (previous != null) {
            previous.closed = true;
            unregisterContainerSession(previous);
            requestContainerSync(previous, "virtual-gui-replaced-container");
        }

        Inventory inventory = new Inventory(type, defaultGuiTitle(key));
        virtualGuiOwnersByInventory.put(inventory, player.getUuid());
        virtualGuiByPlayer.put(player.getUuid(), inventory);
        player.openInventory(inventory);
        sendActionBar(player, Component.text("Mesh GUI opened: " + defaultGuiTitle(key) + " (read-only visual bridge)"));
    }

    private boolean isVirtualGuiEvent(Object inventory, Player player) {
        if (player == null) {
            return false;
        }
        Inventory known = virtualGuiByPlayer.get(player.getUuid());
        if (known == null) {
            return false;
        }
        if (inventory == known) {
            return true;
        }
        if (inventory instanceof Inventory inv) {
            UUID owner = virtualGuiOwnersByInventory.get(inv);
            return owner != null && owner.equals(player.getUuid());
        }
        // While a visual shell is open, some Minestom click paths may report the player's own
        // inventory rather than the top window. Treat the shell as read-only either way so players
        // cannot lose items into an unsynced fake workstation.
        return true;
    }

    private void unregisterVirtualGui(Player player, Object inventory) {
        if (player == null) {
            return;
        }
        Inventory known = virtualGuiByPlayer.remove(player.getUuid());
        if (known != null) {
            virtualGuiOwnersByInventory.remove(known);
        }
        if (inventory instanceof Inventory inv) {
            virtualGuiOwnersByInventory.remove(inv);
        }
    }

    private void requestContainerSync(ContainerSession session, String reason) {
        if (session == null) {
            return;
        }
        if (!markLocalContainerDirtyIfChanged(session)) {
            return;
        }
        synchronized (session) {
            if (session.inFlightSequence != 0L) {
                session.syncQueued = true;
                session.queuedReason = reason;
                return;
            }
        }
        sendContainerSyncNow(session, reason);
    }

    private void sendContainerSyncNow(ContainerSession session, String reason) {
        if (session == null) {
            return;
        }
        List<BlockEntityItemSnapshot> updateItems = snapshotInventoryItems(session);
        BlockEntityGuiState updateGuiState = effectiveGuiState(session);
        String updateContentHash = contentHash(updateItems, updateGuiState, session.blockType());
        String baseContentHash = session.lastAuthoritativeContentHash;
        if (updateContentHash.equals(baseContentHash)) {
            session.locallyDirty = false;
            return;
        }
        ShardRoute owner = directory.ownerForBlock(session.dimension, session.position.blockX(), session.position.blockZ());
        if (healthMonitor.isUnavailable(owner.shardId())) {
            return;
        }
        long seq = sequence.incrementAndGet();
        long baseRevision;
        synchronized (session) {
            if (session.inFlightSequence != 0L) {
                session.syncQueued = true;
                session.queuedReason = reason;
                return;
            }
            baseRevision = session.lastRevision;
            session.lastRequestSequence = seq;
            session.inFlightSequence = seq;
            session.syncQueued = false;
            session.queuedReason = null;
        }
        BlockEntityUpdateRequest request = new BlockEntityUpdateRequest(
                session.playerId,
                seq,
                session.dimension,
                session.position.blockX(),
                session.position.blockY(),
                session.position.blockZ(),
                session.inventorySize,
                updateItems,
                reason,
                baseRevision,
                baseContentHash,
                updateContentHash,
                updateGuiState);

        executor.submit(() -> {
            try {
                BlockEntityUpdateResponse response = shardClient.updateBlockEntity(owner, request);
                if (!response.ok() && !response.stale()) {
                    synchronized (session) {
                        if (seq == session.inFlightSequence) {
                            session.inFlightSequence = 0L;
                        }
                        session.pendingGuiState = null;
                        session.locallyDirty = false;
                    }
                    instance.scheduleNextTick(inst -> refreshPlayerAndContainer(instance.getPlayerByUuid(session.playerId), session));
                    System.err.printf("[gateway] container sync rejected by %s at %d,%d,%d: %s%n",
                            owner.shardId(), session.position.blockX(), session.position.blockY(), session.position.blockZ(), response.message());
                    return;
                }
                if (response.snapshot() == null) {
                    synchronized (session) {
                        if (seq == session.inFlightSequence) {
                            session.inFlightSequence = 0L;
                        }
                        session.pendingGuiState = null;
                        session.locallyDirty = false;
                    }
                    instance.scheduleNextTick(inst -> refreshPlayerAndContainer(instance.getPlayerByUuid(session.playerId), session));
                    System.err.printf("[gateway] container sync returned no snapshot from %s at %d,%d,%d: %s%n",
                            owner.shardId(), session.position.blockX(), session.position.blockY(), session.position.blockZ(), response.message());
                    return;
                }

                // Keep this session marked as in-flight while publishing the authoritative snapshot
                // into the store. That lets handleAuthoritativeBlockEntitySnapshot refresh the other
                // viewers immediately while avoiding a mid-click overwrite of this player's local
                // final inventory. Player-scoped containers such as ender chests are applied only to
                // the owning session so one player's contents cannot leak to another viewer at the
                // same block position.
                if (!BlockEntityContainerSlots.isPlayerScopedContainer(session.blockType())) {
                    blockEntityStore.upsert(response.snapshot());
                }

                if (response.stale()) {
                    // A stale response means this player's local top-inventory was based on an old
                    // Paper state. Do not replay queued local clicks on top of the newer Paper state,
                    // because that is exactly how duplicate/delete/last-close-wins bugs are created.
                    synchronized (session) {
                        if (seq == session.inFlightSequence) {
                            session.inFlightSequence = 0L;
                        }
                        session.syncQueued = false;
                        session.queuedReason = null;
                        session.locallyDirty = false;
                        session.lastRevision = Math.max(session.lastRevision, response.snapshot().revision());
                        session.lastSnapshotMillis = Math.max(session.lastSnapshotMillis, response.snapshot().updatedAtMillis());
                        session.lastAuthoritativeSnapshot = response.snapshot();
                        session.lastAuthoritativeContentHash = contentHash(response.snapshot());
                        session.pendingGuiState = null;
                    }
                    ContainerSession current = containerSessionsByPlayer.get(session.playerId);
                    if (current == session) {
                        instance.scheduleNextTick(inst -> applyContainerSnapshotToSession(session, response.snapshot(), "stale-refresh"));
                    }
                    return;
                }

                boolean sendQueued;
                String queuedReason;
                synchronized (session) {
                    if (seq == session.inFlightSequence) {
                        session.inFlightSequence = 0L;
                    }
                    sendQueued = session.syncQueued;
                    queuedReason = session.queuedReason == null ? "queued-container-sync" : session.queuedReason;
                    session.syncQueued = false;
                    session.queuedReason = null;
                    session.lastRevision = Math.max(session.lastRevision, response.snapshot().revision());
                    session.lastSnapshotMillis = Math.max(session.lastSnapshotMillis, response.snapshot().updatedAtMillis());
                    session.lastAuthoritativeSnapshot = response.snapshot();
                    session.lastAuthoritativeContentHash = contentHash(response.snapshot());
                    session.pendingGuiState = null;
                    session.locallyDirty = false;
                }

                if (sendQueued) {
                    instance.scheduleNextTick(inst -> sendContainerSyncNow(session, queuedReason));
                    return;
                }

                ContainerSession current = containerSessionsByPlayer.get(session.playerId);
                if (current == session && seq == session.lastRequestSequence) {
                    applyContainerSnapshotToSession(session, response.snapshot(), "sync-response");
                }
            } catch (Exception e) {
                synchronized (session) {
                    if (seq == session.inFlightSequence) {
                        session.inFlightSequence = 0L;
                    }
                    session.pendingGuiState = null;
                    session.locallyDirty = false;
                }
                instance.scheduleNextTick(inst -> refreshPlayerAndContainer(instance.getPlayerByUuid(session.playerId), session));
                System.err.printf("[gateway] container sync to %s failed at %d,%d,%d: %s%n",
                        owner.shardId(), session.position.blockX(), session.position.blockY(), session.position.blockZ(), e.getMessage());
            }
        });
    }


    private boolean tryToggleCrafterSlotState(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null || event.getInventory() != session.inventory) {
            return false;
        }
        if (!BlockEntityContainerSlots.isCrafter(session.blockType())) {
            return false;
        }
        int slot = event.getSlot();
        if (slot < 0 || slot >= BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE) {
            return false;
        }
        if (!isSimpleCrafterToggleClick(event.getClick())) {
            return false;
        }
        ItemStack cursor = event.getPlayer() == null ? ItemStack.AIR : event.getPlayer().getInventory().getCursorItem();
        if (!ItemStackTransfer.isEmptyItem(cursor)) {
            return false;
        }
        ItemStack clicked = session.inventory.getItemStack(slot);
        if (!ItemStackTransfer.isEmptyItem(clicked)) {
            return false;
        }

        BlockEntityGuiState base = effectiveGuiState(session);
        BlockEntityGuiState next = base.isCrafter()
                ? base.toggleCrafterDisabledSlot(slot)
                : BlockEntityGuiState.crafter(0, false).toggleCrafterDisabledSlot(slot);
        event.setCancelled(true);
        session.pendingGuiState = next;
        session.locallyDirty = true;
        crafterSlotStateBridge.sendState(event.getPlayer(), session.inventory, next);
        requestContainerSync(session, "crafter-slot-state-toggle");
        sendActionBar(event.getPlayer(), Component.text(next.isCrafterSlotDisabled(slot)
                ? "Mesh crafter slot disabled"
                : "Mesh crafter slot enabled"));
        return true;
    }

    private boolean isSimpleCrafterToggleClick(Object click) {
        if (click == null) {
            return false;
        }
        String simpleName = click.getClass().getSimpleName();
        return "Left".equals(simpleName) || "Right".equals(simpleName);
    }


    private boolean tryCancelCrafterDisabledSlotEdit(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null || event.getInventory() != session.inventory) {
            return false;
        }
        if (!BlockEntityContainerSlots.isCrafter(session.blockType())) {
            return false;
        }
        int slot = event.getSlot();
        if (slot < 0 || slot >= BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE) {
            return false;
        }
        if (!effectiveGuiState(session).isCrafterSlotDisabled(slot)) {
            return false;
        }
        event.setCancelled(true);
        refreshPlayerAndContainer(event.getPlayer(), session);
        sendActionBar(event.getPlayer(), Component.text("Mesh crafter slot is disabled"));
        return true;
    }


    private boolean tryCancelBrewingStandInvalidSlotEdit(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null || event.getPlayer() == null || event.getInventory() != session.inventory) {
            return false;
        }
        if (!BrewingStandRules.isBrewingStand(session.blockType())) {
            return false;
        }
        int slot = event.getSlot();
        if (slot < BrewingStandRules.BOTTLE_SLOT_0 || slot > BrewingStandRules.FUEL_SLOT) {
            return false;
        }
        if (ContainerShiftTransactionHandler.isShiftClick(event.getClick())) {
            return false;
        }

        ItemStack cursor = event.getPlayer().getInventory().getCursorItem();
        if (ItemStackTransfer.isEmptyItem(cursor)) {
            if (isLikelyHotbarSwapClick(event.getClick())) {
                // Minestom does not expose the source hotbar stack here. Letting the local
                // fake brewing inventory process a number-key swap can place an unvalidated
                // item into a Paper-controlled slot, which Paper then rejects and appears as
                // an eaten/ghost item to the player. Cancel and refresh instead.
                event.setCancelled(true);
                refreshPlayerAndContainer(event.getPlayer(), session);
                sendActionBar(event.getPlayer(), Component.text("Mesh brewing stand rejected: use valid bottles, ingredients, or fuel"));
                return true;
            }
            // Empty cursor means taking from the brewing stand slot. That is always allowed.
            return false;
        }

        String key = ItemStackTransfer.materialKey(cursor);
        if (BrewingStandRules.acceptsItemInSlot(slot, key)) {
            return false;
        }
        event.setCancelled(true);
        refreshPlayerAndContainer(event.getPlayer(), session);
        sendActionBar(event.getPlayer(), Component.text("Mesh brewing stand rejected: invalid item for that slot"));
        return true;
    }

    private boolean isLikelyHotbarSwapClick(Object click) {
        if (click == null) {
            return false;
        }
        String simpleName = click.getClass().getSimpleName();
        String value = click.toString();
        String combined = ((simpleName == null ? "" : simpleName) + " " + (value == null ? "" : value)).toLowerCase(Locale.ROOT);
        return combined.contains("hotbar")
                || combined.contains("number")
                || combined.contains("held")
                || combined.contains("key");
    }


    private boolean tryCancelOutputSlotWrite(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null || event.getInventory() != session.inventory) {
            return false;
        }
        int slot = event.getSlot();
        if (BlockEntityContainerSlots.isClientReadOnlySlot(session.blockType(), slot)) {
            event.setCancelled(true);
            refreshPlayerAndContainer(event.getPlayer(), session);
            sendActionBar(event.getPlayer(), Component.text("Mesh crafter result preview is Paper-controlled"));
            return true;
        }
        boolean clickedTopOutput = SpecialGuiRules.isFurnaceOutputSlot(session.blockType(), slot);
        if (!clickedTopOutput || ContainerShiftTransactionHandler.isShiftClick(event.getClick())) {
            return false;
        }

        // The output slot is Paper-produced. Empty-output clicks are always attempts to put
        // something into that slot, so cancel them locally instead of letting a ghost item appear.
        // Non-empty output clicks are left alone so the player can take the smelted result; Paper
        // still rejects impossible output mutations if the local client tries anything unusual.
        ItemStack output = session.inventory.getItemStack(slot);
        if (!ItemStackTransfer.isEmptyItem(output)) {
            return false;
        }
        event.setCancelled(true);
        refreshPlayerAndContainer(event.getPlayer(), session);
        sendActionBar(event.getPlayer(), Component.text("Mesh furnace output is Paper-controlled"));
        return true;
    }


    private void refreshPlayerAndContainer(Player player, ContainerSession session) {
        if (session != null && session.lastAuthoritativeSnapshot != null) {
            refreshInventoryContents(session.inventory, session.lastAuthoritativeSnapshot);
            refreshClientOnlyDisplaySlots(player, session, session.lastAuthoritativeSnapshot);
        }
        if (player != null) {
            player.getInventory().update(player);
        }
    }


    private void capturePendingInventoryDrop(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null) {
            return;
        }
        if (!isDropClick(event.getClick())) {
            return;
        }
        int slot = event.getSlot();
        if (slot < 0 || slot >= session.inventorySize) {
            // Cursor drops and player-inventory drops need a player-inventory bridge before they can
            // be made fully Paper-authoritative. Top-container slot drops can be computed exactly by
            // comparing the container slot before/after Minestom applies the click.
            return;
        }
        ItemStack clicked = event.getClickedItem();
        if (clicked == null || clicked.isAir() || clicked.material() == null || clicked.amount() <= 0) {
            return;
        }
        BlockEntityItemSnapshot metadataSource = matchingPreviousItem(session.lastAuthoritativeSnapshot, slot,
                clicked.material().key().asString(), clicked.amount(), ConcurrentHashMap.newKeySet());
        session.pendingInventoryDrop = new PendingInventoryDrop(
                slot,
                clicked.material().key().asString(),
                clicked.amount(),
                metadataSource == null ? null : metadataSource.displayName(),
                metadataSource == null ? null : metadataSource.itemStackData(),
                System.currentTimeMillis());
    }

    private void routePendingInventoryDrop(Player player, ContainerSession session) {
        PendingInventoryDrop pending = session == null ? null : session.pendingInventoryDrop;
        if (player == null || session == null || pending == null) {
            return;
        }
        session.pendingInventoryDrop = null;
        if (System.currentTimeMillis() - pending.createdAtMillis() > 1_000L) {
            return;
        }
        if (pending.slot() < 0 || pending.slot() >= session.inventorySize) {
            return;
        }
        ItemStack after = session.inventory.getItemStack(pending.slot());
        int afterAmount = 0;
        if (after != null && !after.isAir() && after.material() != null
                && after.material().key().asString().equalsIgnoreCase(pending.itemKey())) {
            afterAmount = Math.max(0, after.amount());
        }
        int removed = pending.amountBefore() - afterAmount;
        if (removed <= 0) {
            return;
        }
        routeGatewaySpawnedItem(player, pending.itemKey(), removed, pending.itemStackData(), "gateway-container-drop");
    }

    private void routeGatewaySpawnedItem(Player player, String itemKey, int amount, String itemStackData, String reason) {
        if (player == null || itemKey == null || itemKey.isBlank() || amount <= 0) {
            return;
        }
        DropMotion motion = vanillaLikeDropMotion(player);
        String dimension = playerDimensions.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, motion.x(), motion.z());
        if (healthMonitor.isUnavailable(owner.shardId())) {
            sendActionBar(player, Component.text("Item drop denied: shard " + owner.shardId() + " is " + healthMonitor.stateName(owner.shardId())));
            return;
        }
        String entityId = "gateway-container-drop-" + UUID.randomUUID();
        MeshEntitySnapshot snapshot = new MeshEntitySnapshot(
                entityId,
                owner.shardId(),
                dimension,
                "minecraft:item",
                motion.x(),
                motion.y(),
                motion.z(),
                player.getPosition().yaw(),
                player.getPosition().pitch(),
                null,
                null,
                itemKey,
                amount,
                itemStackData,
                motion.velocityX(),
                motion.velocityY(),
                motion.velocityZ());
        EntityTransferRequest request = new EntityTransferRequest(
                reason + "-" + sequence.incrementAndGet(),
                entityId,
                "gateway",
                owner.shardId(),
                snapshot,
                reason);
        executor.submit(() -> {
            try {
                EntityTransferResponse response = shardClient.importEntity(owner, request);
                if (!response.ok()) {
                    sendActionBar(player, Component.text("Item drop rejected by " + owner.shardId() + ": " + response.message()));
                }
            } catch (Exception e) {
                System.err.printf("[gateway] inventory item drop route to %s failed for %s: %s%n", owner.shardId(), entityId, e.getMessage());
                sendActionBar(player, Component.text("Item drop failed: " + owner.shardId()));
            }
        });
    }

    private DropMotion vanillaLikeDropMotion(Player player) {
        Pos position = player.getPosition();
        Vec direction = lookDirection(position.yaw(), position.pitch());
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double spreadX = random.nextDouble(-INVENTORY_DROP_RANDOM_SPREAD, INVENTORY_DROP_RANDOM_SPREAD);
        double spreadY = random.nextDouble(-INVENTORY_DROP_RANDOM_SPREAD, INVENTORY_DROP_RANDOM_SPREAD);
        double spreadZ = random.nextDouble(-INVENTORY_DROP_RANDOM_SPREAD, INVENTORY_DROP_RANDOM_SPREAD);
        double x = position.x() + direction.x() * INVENTORY_DROP_FORWARD_OFFSET;
        double y = position.y() + PLAYER_EYE_HEIGHT_BLOCKS - 0.30D + direction.y() * 0.12D;
        double z = position.z() + direction.z() * INVENTORY_DROP_FORWARD_OFFSET;
        double vx = direction.x() * INVENTORY_DROP_FORWARD_VELOCITY + spreadX;
        double vy = direction.y() * INVENTORY_DROP_FORWARD_VELOCITY + INVENTORY_DROP_UPWARD_VELOCITY + spreadY;
        double vz = direction.z() * INVENTORY_DROP_FORWARD_VELOCITY + spreadZ;
        return new DropMotion(x, y, z, vx, vy, vz);
    }

    private static Vec lookDirection(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRad);
        double x = -Math.sin(yawRad) * cosPitch;
        double y = -Math.sin(pitchRad);
        double z = Math.cos(yawRad) * cosPitch;
        return new Vec(x, y, z);
    }

    private static boolean isDropClick(Object click) {
        if (click == null) {
            return false;
        }
        String simpleName = click.getClass().getSimpleName();
        if (simpleName != null && simpleName.toLowerCase(Locale.ROOT).contains("drop")) {
            return true;
        }
        String value = click.toString();
        return value != null && value.toLowerCase(Locale.ROOT).contains("drop");
    }


    private void registerContainerSession(ContainerSession session) {
        if (session == null) {
            return;
        }
        containerSessionsByInventory.put(session.inventory, session);
        containerSessionsByPlayer.put(session.playerId, session);
        containerSessionsByPosition
                .computeIfAbsent(BlockEntityStore.positionKey(session.position.blockX(), session.position.blockY(), session.position.blockZ()), ignored -> ConcurrentHashMap.newKeySet())
                .add(session);
    }

    private void unregisterContainerSession(ContainerSession session) {
        if (session == null) {
            return;
        }
        containerSessionsByInventory.remove(session.inventory, session);
        containerSessionsByPlayer.remove(session.playerId, session);
        long key = BlockEntityStore.positionKey(session.position.blockX(), session.position.blockY(), session.position.blockZ());
        Set<ContainerSession> sessions = containerSessionsByPosition.get(key);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                containerSessionsByPosition.remove(key, sessions);
            }
        }
    }

    private ContainerSession containerSessionFor(Object inventory, Player player) {
        ContainerSession session = inventory == null ? null : containerSessionsByInventory.get(inventory);
        if (session == null && player != null) {
            session = containerSessionsByPlayer.get(player.getUuid());
        }
        return session;
    }

    private boolean isNewerContainerSnapshot(BlockEntitySnapshot snapshot, ContainerSession session) {
        if (snapshot == null || session == null) {
            return false;
        }
        return snapshot.revision() > session.lastRevision
                || (snapshot.revision() == session.lastRevision && snapshot.updatedAtMillis() > session.lastSnapshotMillis);
    }

    private void shareLocalContainerPreview(ContainerSession source, String reason) {
        if (source == null || source.closed) {
            return;
        }
        if (BlockEntityContainerSlots.isPlayerScopedContainer(source.blockType())) {
            return;
        }
        long key = BlockEntityStore.positionKey(source.position.blockX(), source.position.blockY(), source.position.blockZ());
        Set<ContainerSession> sessions = containerSessionsByPosition.get(key);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        BlockEntitySnapshot preview = snapshotFromSession(source, System.currentTimeMillis(), source.lastRevision);
        for (ContainerSession session : sessions) {
            if (session == source || session.closed || !session.shardId.equals(source.shardId)) {
                continue;
            }
            if (session.inFlightSequence != 0L) {
                continue;
            }
            instance.scheduleNextTick(inst -> {
                if (containerSessionsByInventory.get(session.inventory) == session && !session.closed) {
                    refreshInventoryContents(session.inventory, preview);
                    Player viewer = instance.getPlayerByUuid(session.playerId);
                    refreshClientOnlyDisplaySlots(viewer, session, preview);
                    session.lastPreviewContentHash = contentHash(preview);
                }
            });
        }
    }

    private BlockEntitySnapshot snapshotFromSession(ContainerSession session, long updatedAtMillis, long revision) {
        BlockEntitySnapshot previous = session.lastAuthoritativeSnapshot;
        return new BlockEntitySnapshot(
                session.shardId,
                session.position.blockX(),
                session.position.blockY(),
                session.position.blockZ(),
                previous == null || previous.type() == null ? "minecraft:container" : previous.type(),
                List.of(),
                "black",
                false,
                previous == null ? null : previous.customName(),
                session.inventorySize,
                snapshotInventoryItems(session),
                updatedAtMillis,
                revision,
                effectiveGuiState(session));
    }

    private void handleAuthoritativeBlockEntitySnapshot(BlockEntitySnapshot snapshot) {
        if (snapshot == null || !snapshot.hasContainerContents()) {
            return;
        }
        if (BlockEntityContainerSlots.isPlayerScopedContainer(snapshot.type())) {
            return;
        }
        long key = BlockEntityStore.positionKey(snapshot.blockX(), snapshot.blockY(), snapshot.blockZ());
        Set<ContainerSession> sessions = containerSessionsByPosition.get(key);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (ContainerSession session : sessions) {
            if (!session.shardId.equals(snapshot.shardId())) {
                continue;
            }
            if (session.inFlightSequence != 0L || session.locallyDirty) {
                // The player's own local click is being committed to Paper or is waiting to be
                // committed. Its response will either accept and refresh this session or reject as
                // stale and refresh it from the newest Paper snapshot. Avoid overwriting an in-flight
                // local click mid-tick.
                continue;
            }
            if (!isNewerContainerSnapshot(snapshot, session)) {
                continue;
            }
            instance.scheduleNextTick(inst -> {
                if (containerSessionsByInventory.get(session.inventory) == session) {
                    applyContainerSnapshotToSession(session, snapshot, "authoritative-delta");
                }
            });
        }
    }

    private void applyContainerSnapshotToSession(ContainerSession session, BlockEntitySnapshot snapshot, String reason) {
        if (session == null || snapshot == null) {
            return;
        }
        if (snapshot.inventorySize() != session.inventorySize) {
            return;
        }
        session.lastSnapshotMillis = Math.max(session.lastSnapshotMillis, snapshot.updatedAtMillis());
        session.lastRevision = Math.max(session.lastRevision, snapshot.revision());
        session.lastAuthoritativeSnapshot = snapshot;
        session.lastAuthoritativeContentHash = contentHash(snapshot);
        session.lastPreviewContentHash = null;
        session.pendingGuiState = null;
        session.locallyDirty = false;
        refreshInventoryContents(session.inventory, snapshot);
        Player viewer = instance.getPlayerByUuid(session.playerId);
        refreshClientOnlyDisplaySlots(viewer, session, snapshot);
        guiAnimationApplier.apply(session.inventory, snapshot);
        session.lastGuiStateHash = guiAnimationApplier.fingerprint(snapshot);
    }

    private boolean markLocalContainerDirtyIfChanged(ContainerSession session) {
        if (session == null) {
            return false;
        }
        String currentHash = contentHash(snapshotInventoryItems(session), effectiveGuiState(session), session.blockType());
        if (!session.locallyDirty && currentHash.equals(session.lastPreviewContentHash)) {
            // Another viewer's local preview updated this window before Paper replied. Treat it as
            // display-only until an authoritative delta arrives or this player makes a different edit.
            return false;
        }
        boolean changed = !currentHash.equals(session.lastAuthoritativeContentHash);
        session.locallyDirty = changed;
        return changed;
    }

    private static List<BlockEntityItemSnapshot> writableSnapshotItems(BlockEntitySnapshot snapshot) {
        return BlockEntityContainerSlots.writableItems(snapshot);
    }

    private BlockEntityGuiState effectiveGuiState(ContainerSession session) {
        if (session == null) {
            return BlockEntityGuiState.EMPTY;
        }
        if (session.pendingGuiState != null) {
            return session.pendingGuiState;
        }
        return session.lastAuthoritativeSnapshot == null || session.lastAuthoritativeSnapshot.guiState() == null
                ? BlockEntityGuiState.EMPTY
                : session.lastAuthoritativeSnapshot.guiState();
    }

    private static String contentHash(BlockEntitySnapshot snapshot) {
        if (snapshot == null) {
            return contentHash(List.of(), BlockEntityGuiState.EMPTY, "");
        }
        return contentHash(writableSnapshotItems(snapshot), snapshot.guiState(), snapshot.type());
    }

    private static String contentHash(List<BlockEntityItemSnapshot> items) {
        return contentHash(items, BlockEntityGuiState.EMPTY, "");
    }

    private static String contentHash(List<BlockEntityItemSnapshot> items, BlockEntityGuiState guiState, String blockType) {
        List<BlockEntityItemSnapshot> normalized = new ArrayList<>(items == null ? List.of() : items);
        normalized.sort((a, b) -> Integer.compare(a.slot(), b.slot()));
        StringBuilder builder = new StringBuilder();
        for (BlockEntityItemSnapshot item : normalized) {
            if (item == null || item.amount() <= 0) {
                continue;
            }
            builder.append(item.slot()).append(':')
                    .append(item.item() == null ? "minecraft:air" : item.item().toLowerCase(Locale.ROOT)).append(':')
                    .append(item.amount()).append(':')
                    .append(item.itemStackData() == null ? 0 : item.itemStackData().hashCode()).append(':')
                    .append(item.itemData() == null ? 0 : item.itemData().hashCode()).append(':')
                    .append(item.displayName() == null ? 0 : item.displayName().hashCode()).append(';');
        }
        String itemState = builder.length() == 0 ? "empty" : builder.toString();
        String guiStateHash = guiState == null ? "none" : guiState.containerStateFingerprint(blockType);
        String fullState = itemState + "|gui=" + guiStateHash;
        return Integer.toHexString(fullState.hashCode()) + ":" + fullState;
    }

    private List<BlockEntityItemSnapshot> snapshotInventoryItems(ContainerSession session) {
        if (session == null) {
            return List.of();
        }
        return snapshotInventoryItems(session.inventory, session.inventorySize, session.lastAuthoritativeSnapshot);
    }

    private List<BlockEntityItemSnapshot> snapshotInventoryItems(Inventory inventory, int inventorySize, BlockEntitySnapshot previousSnapshot) {
        if (inventory == null || inventorySize <= 0) {
            return List.of();
        }
        String blockType = previousSnapshot == null ? "" : previousSnapshot.type();
        int size = Math.min(BlockEntityContainerSlots.storageSize(blockType, inventorySize), inventory.getSize());
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        Set<Integer> consumedPreviousSlots = ConcurrentHashMap.newKeySet();
        for (int slot = 0; slot < size; slot++) {
            ItemStack item = inventory.getItemStack(slot);
            if (item == null || item.isAir() || item.material() == null || item.amount() <= 0) {
                continue;
            }
            String key = item.material().key().asString();
            int amount = item.amount();
            BlockEntityItemSnapshot metadataSource = matchingPreviousItem(previousSnapshot, slot, key, amount, consumedPreviousSlots);
            String displayName = metadataSource == null ? null : metadataSource.displayName();
            String itemStackData = metadataSource == null ? null : metadataSource.itemStackData();
            String itemData = potionItemBridge.structuredItemDataForGatewayStack(item, metadataSource, blockType, slot);
            items.add(new BlockEntityItemSnapshot(slot, key, amount, displayName, itemStackData, itemData));
        }
        return items;
    }

    private BlockEntityItemSnapshot matchingPreviousItem(BlockEntitySnapshot previousSnapshot,
                                                         int preferredSlot,
                                                         String itemKey,
                                                         int amount,
                                                         Set<Integer> consumedPreviousSlots) {
        if (previousSnapshot == null || previousSnapshot.items() == null) {
            return null;
        }
        for (BlockEntityItemSnapshot previous : previousSnapshot.items()) {
            if (previous == null || previous.slot() != preferredSlot || consumedPreviousSlots.contains(previous.slot())) {
                continue;
            }
            if (sameItemShell(previous, itemKey, amount) && (previous.itemStackData() != null || previous.itemData() != null)) {
                consumedPreviousSlots.add(previous.slot());
                return previous;
            }
        }
        for (BlockEntityItemSnapshot previous : previousSnapshot.items()) {
            if (previous == null || consumedPreviousSlots.contains(previous.slot())) {
                continue;
            }
            if (sameItemShell(previous, itemKey, amount) && (previous.itemStackData() != null || previous.itemData() != null)) {
                consumedPreviousSlots.add(previous.slot());
                return previous;
            }
        }
        return null;
    }

    private boolean sameItemShell(BlockEntityItemSnapshot previous, String itemKey, int amount) {
        return previous.amount() == amount && previous.item() != null && previous.item().equalsIgnoreCase(itemKey);
    }

    private void refreshInventoryContents(Inventory inventory, BlockEntitySnapshot snapshot) {
        if (inventory == null || snapshot == null) {
            return;
        }
        int clientSize = Math.max(0, inventory.getSize());
        for (int slot = 0; slot < clientSize; slot++) {
            inventory.setItemStack(slot, ItemStack.AIR);
        }
        for (BlockEntityItemSnapshot item : snapshot.items()) {
            if (item == null || !BlockEntityContainerSlots.isClientVisibleSlot(snapshot.type(), item.slot(), snapshot.inventorySize(), clientSize)) {
                continue;
            }
            Material material = materialFromKey(item.item());
            if (material == null || material == Material.AIR || item.amount() <= 0) {
                continue;
            }
            inventory.setItemStack(item.slot(), potionItemBridge.itemStackForSnapshot(item, material));
        }
    }

    private void refreshClientOnlyDisplaySlots(Player player, ContainerSession session, BlockEntitySnapshot snapshot) {
        if (player == null || session == null || snapshot == null) {
            return;
        }
        if (!BlockEntityContainerSlots.isCrafter(snapshot.type())) {
            return;
        }
        BlockEntityGuiState displayState = session.pendingGuiState != null ? session.pendingGuiState : snapshot.guiState();
        crafterSlotStateBridge.sendState(player, session.inventory, displayState);
        ItemStack preview = ItemStack.AIR;
        for (BlockEntityItemSnapshot item : snapshot.items()) {
            if (item == null || !BlockEntityContainerSlots.isReadOnlyDisplaySlot(snapshot.type(), item.slot())) {
                continue;
            }
            Material material = materialFromKey(item.item());
            if (material == null || material == Material.AIR || item.amount() <= 0) {
                continue;
            }
            preview = potionItemBridge.itemStackForSnapshot(item, material);
            break;
        }
        crafterPreviewBridge.sendPreview(player, session.inventory, preview);
    }


    private InventoryType inventoryTypeForSnapshot(BlockEntitySnapshot snapshot) {
        if (snapshot == null) {
            return InventoryType.CHEST_3_ROW;
        }
        String type = snapshot.type() == null ? "" : snapshot.type().toLowerCase(Locale.ROOT);
        InventoryType specific = containerGuiTypeForBlockKey(type);
        if (specific != null) {
            return specific;
        }
        return inventoryTypeForSize(snapshot.inventorySize());
    }

    private InventoryType inventoryTypeForSize(int size) {
        if (size <= 9) return InventoryType.CHEST_1_ROW;
        if (size <= 18) return InventoryType.CHEST_2_ROW;
        if (size <= 27) return InventoryType.CHEST_3_ROW;
        if (size <= 36) return InventoryType.CHEST_4_ROW;
        if (size <= 45) return InventoryType.CHEST_5_ROW;
        return InventoryType.CHEST_6_ROW;
    }

    private InventoryType containerGuiTypeForBlockKey(String key) {
        if (key == null) {
            return null;
        }
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "minecraft:furnace" -> inventoryTypeNamed("FURNACE", InventoryType.CHEST_1_ROW);
            case "minecraft:blast_furnace" -> inventoryTypeNamed("BLAST_FURNACE", inventoryTypeNamed("FURNACE", InventoryType.CHEST_1_ROW));
            case "minecraft:smoker" -> inventoryTypeNamed("SMOKER", inventoryTypeNamed("FURNACE", InventoryType.CHEST_1_ROW));
            case "minecraft:brewing_stand" -> inventoryTypeNamed("BREWING_STAND", InventoryType.CHEST_1_ROW);
            case "minecraft:hopper" -> inventoryTypeNamed("HOPPER", InventoryType.CHEST_1_ROW);
            case "minecraft:dispenser", "minecraft:dropper" -> inventoryTypeNamed("WINDOW_3X3", InventoryType.CHEST_1_ROW);
            case "minecraft:crafter" -> inventoryTypeNamed("CRAFTER_3X3", inventoryTypeNamed("WINDOW_3X3", InventoryType.CHEST_1_ROW));
            default -> {
                if (key.toLowerCase(Locale.ROOT).endsWith("_shulker_box") || key.equalsIgnoreCase("minecraft:shulker_box")) {
    yield inventoryTypeNamed("SHULKER_BOX", InventoryType.CHEST_3_ROW);
                }
                yield null;
            }
        };
    }

    private InventoryType virtualGuiTypeForBlockKey(String key) {
        if (key == null) {
            return null;
        }
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "minecraft:crafting_table" -> inventoryTypeNamed("CRAFTING", inventoryTypeNamed("WINDOW_3X3", InventoryType.CHEST_1_ROW));
            case "minecraft:cartography_table" -> inventoryTypeNamed("CARTOGRAPHY", InventoryType.CHEST_1_ROW);
            case "minecraft:smithing_table" -> inventoryTypeNamed("SMITHING", InventoryType.CHEST_1_ROW);
            case "minecraft:stonecutter" -> inventoryTypeNamed("STONE_CUTTER", InventoryType.CHEST_1_ROW);
            case "minecraft:grindstone" -> inventoryTypeNamed("GRINDSTONE", InventoryType.CHEST_1_ROW);
            case "minecraft:loom" -> inventoryTypeNamed("LOOM", InventoryType.CHEST_1_ROW);
            case "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil" -> inventoryTypeNamed("ANVIL", InventoryType.CHEST_1_ROW);
            case "minecraft:enchanting_table" -> inventoryTypeNamed("ENCHANTMENT", InventoryType.CHEST_1_ROW);
            case "minecraft:beacon" -> inventoryTypeNamed("BEACON", InventoryType.CHEST_1_ROW);
            case "minecraft:lectern" -> inventoryTypeNamed("LECTERN", InventoryType.CHEST_1_ROW);
            default -> null;
        };
    }

    private InventoryType inventoryTypeNamed(String name, InventoryType fallback) {
        try {
            return InventoryType.valueOf(name);
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private String inventoryTitle(BlockEntitySnapshot snapshot) {
        if (snapshot.customName() != null && !snapshot.customName().isBlank()) {
            return snapshot.customName();
        }
        return defaultGuiTitle(snapshot.type());
    }

    private String defaultGuiTitle(String blockKey) {
        if (blockKey == null || blockKey.isBlank()) {
            return "Container";
        }
        return switch (blockKey.toLowerCase(Locale.ROOT)) {
            case "minecraft:chest" -> "Chest";
            case "minecraft:trapped_chest" -> "Trapped Chest";
            case "minecraft:barrel" -> "Barrel";
            case "minecraft:furnace" -> "Furnace";
            case "minecraft:blast_furnace" -> "Blast Furnace";
            case "minecraft:smoker" -> "Smoker";
            case "minecraft:brewing_stand" -> "Brewing Stand";
            case "minecraft:hopper" -> "Hopper";
            case "minecraft:dispenser" -> "Dispenser";
            case "minecraft:dropper" -> "Dropper";
            case "minecraft:crafter" -> "Crafter";
            case "minecraft:ender_chest" -> "Ender Chest";
            case "minecraft:crafting_table" -> "Crafting";
            case "minecraft:cartography_table" -> "Cartography Table";
            case "minecraft:smithing_table" -> "Smithing Table";
            case "minecraft:stonecutter" -> "Stonecutter";
            case "minecraft:grindstone" -> "Grindstone";
            case "minecraft:loom" -> "Loom";
            case "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil" -> "Repair & Name";
            case "minecraft:enchanting_table" -> "Enchant";
            case "minecraft:beacon" -> "Beacon";
            case "minecraft:lectern" -> "Lectern";
            default -> {
                if (blockKey.toLowerCase(Locale.ROOT).endsWith("_shulker_box") || blockKey.equalsIgnoreCase("minecraft:shulker_box")) {
                    yield "Shulker Box";
                }
                String bare = blockKey.contains(":") ? blockKey.substring(blockKey.indexOf(':') + 1) : blockKey;
    yield humanizeKey(bare);
            }
        };
    }

    private static String humanizeKey(String key) {
        if (key == null || key.isBlank()) {
            return "Container";
        }
        String[] parts = key.replace('_', ' ').split(" ");
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) continue;
            if (builder.length() > 0) builder.append(' ');
            builder.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return builder.length() == 0 ? "Container" : builder.toString();
    }

    private Material materialFromKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.contains(":") ? key.toLowerCase(Locale.ROOT) : "minecraft:" + key.toLowerCase(Locale.ROOT);
        for (Material material : Material.values()) {
            if (material.key().asString().equals(normalized)) {
                return material;
            }
        }
        return null;
    }

    private boolean canPlaceBlocks(Player player) {
        if (player == null || player.getGameMode() == null) return true;
        return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.CREATIVE;
    }

    private boolean canBreakBlocks(Player player) {
        if (player == null || player.getGameMode() == null) return true;
        return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.CREATIVE;
    }

    private String blockEditDenyReason(Player player) {
        if (player == null || player.getGameMode() == null) return "unknown game mode";
        return switch (player.getGameMode()) {
            case SPECTATOR -> "spectator mode";
            case ADVENTURE -> "adventure mode requires CanPlaceOn for placement; break requires CanDestroy/CanBreak";
            default -> "game mode " + player.getGameMode().name().toLowerCase(Locale.ROOT);
        };
    }


    private void consumePlacedItemIfNeeded(Player player, PlayerHand hand, String placedBlockKey) {
        if (player == null || hand == null || player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        EquipmentSlot slot = hand == PlayerHand.OFF ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            ItemStack held = player.getEquipment(slot);
            if (held == null || held.isAir() || held.material() == null || held.amount() <= 0) {
                return;
            }
            String heldKey = held.material().key().asString();
            if (placedBlockKey != null && !placedBlockKey.isBlank() && !heldKey.equalsIgnoreCase(placedBlockKey)) {
                return;
            }
            player.setEquipment(slot, ItemStackTransfer.decrementItem(held, 1));
            player.getInventory().update(player);
        });
    }


    private void routeMutation(Player player, String action, int blockX, int y, int blockZ, String block, int clientSequence, String blockFace, float playerYaw, float cursorX, float cursorY, float cursorZ, boolean insideBlock, boolean optimisticClientMutation) {
        routeMutation(player, action, blockX, y, blockZ, block, clientSequence, blockFace, playerYaw, cursorX, cursorY, cursorZ, insideBlock, optimisticClientMutation, false, null);
    }

    private void routeMutation(Player player, String action, int blockX, int y, int blockZ, String block, int clientSequence, String blockFace, float playerYaw, float cursorX, float cursorY, float cursorZ, boolean insideBlock, boolean optimisticClientMutation, PlayerHand placementHand) {
        routeMutation(player, action, blockX, y, blockZ, block, clientSequence, blockFace, playerYaw, cursorX, cursorY, cursorZ, insideBlock, optimisticClientMutation, false, placementHand);
    }

    private void routeMutation(Player player, String action, int blockX, int y, int blockZ, String block, int clientSequence, String blockFace, float playerYaw, float cursorX, float cursorY, float cursorZ, boolean insideBlock, boolean optimisticClientMutation, boolean dropItems, PlayerHand placementHand) {
        String dimension = playerDimensions.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, blockX, blockZ);
        routeMutation(player, dimension, owner, action, blockX, y, blockZ, block, clientSequence, blockFace, playerYaw,
                cursorX, cursorY, cursorZ, insideBlock, optimisticClientMutation, dropItems, placementHand,
                new BlockVec(blockX, y, blockZ), false);
    }

    private void routeMutation(Player player,
                               String dimension,
                               ShardRoute owner,
                               String action,
                               int blockX,
                               int y,
                               int blockZ,
                               String block,
                               int clientSequence,
                               String blockFace,
                               float playerYaw,
                               float cursorX,
                               float cursorY,
                               float cursorZ,
                               boolean insideBlock,
                               boolean optimisticClientMutation,
                               boolean dropItems,
                               PlayerHand placementHand,
                               BlockVec localRefreshPosition,
                               boolean throughPortal) {
        if (healthMonitor.isUnavailable(owner.shardId())) {
            sendActionBar(player, Component.text("Mesh block action denied: shard " + owner.shardId() + " is " + healthMonitor.stateName(owner.shardId())));
            if (!throughPortal) {
                deferPrediction(player, clientSequence);
                completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence);
            } else if (localRefreshPosition != null) {
                resendCurrentBlock(player, localRefreshPosition.blockX(), localRefreshPosition.blockY(), localRefreshPosition.blockZ());
            }
            return;
        }

        UUID playerId = player.getUuid();
        long seq = sequence.incrementAndGet();
        boolean authoritativePaperInventory = !throughPortal
                && ((BlockMutationRequest.PLACE.equals(action) && placementHand != null)
                    || BlockMutationRequest.BREAK.equals(action))
                && owner.shardId().equals(paperInventoryShard.apply(playerId));
        BlockMutationRequest request = new BlockMutationRequest(playerId, seq, action, dimension,
                blockX, y, blockZ, block, blockFace, playerYaw, cursorX, cursorY, cursorZ,
                insideBlock, dropItems, throughPortal,
                placementHand == PlayerHand.OFF ? "OFF_HAND" : "MAIN_HAND",
                authoritativePaperInventory);

        ItemStack breakTool = BlockMutationRequest.BREAK.equals(action)
                ? player.getEquipment(EquipmentSlot.MAIN_HAND) : null;
        // Gateway's world is authoritative cache, not a second speculative client.
        if (!throughPortal) deferPrediction(player, clientSequence);
        try {
        Runnable mutation = () -> {
            if (!player.isOnline()) return;
            try {
                BlockMutationResponse response = shardClient.mutateBlock(owner, request);
                if (!response.ok()) {
                    System.err.printf("[gateway] block %s rejected by %s at %s %d,%d,%d: %s%n",
                            action, owner.shardId(), dimension, blockX, y, blockZ, response.message());
                    if (localRefreshPosition != null) {
                        if (throughPortal) {
                            repaintThroughPortalInteractionBlock(player, localRefreshPosition, response.snapshot(), 0L);
                        }
                    }
                    if (!throughPortal) {
                        PaperLiveBlockBridge bridge = doorInteractionBridge;
                        if (bridge == null || !bridge.reconcileMutation(owner.shardId(), dimension, blockX, y, blockZ,
                                response.authoritativeBlocks(), player, () -> acknowledge(player, clientSequence))) {
                            completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence);
                        }
                    }
                    sendActionBar(player, Component.text("Mesh block action rejected by " + owner.shardId() + ": " + response.message()));
                    return;
                }
                if (!throughPortal) {
                    PaperLiveBlockBridge bridge = doorInteractionBridge;
                    boolean doorUse = BlockMutationRequest.INTERACT.equals(action)
                            && block != null && block.endsWith("_door");
                    boolean reconciled = bridge != null && (doorUse
                            ? bridge.reconcileDoorInteraction(owner.shardId(), dimension, blockX, y, blockZ,
                                    response.authoritativeBlocks(), player, () -> acknowledge(player, clientSequence))
                            : bridge.reconcileMutation(owner.shardId(), dimension, blockX, y, blockZ,
                                    response.authoritativeBlocks(), player, () -> acknowledge(player, clientSequence)));
                    if (!reconciled) {
                        System.err.printf("[gateway] missing/invalid prediction result player=%s shard=%s at %s %d,%d,%d%n",
                                player.getUsername(), owner.shardId(), dimension, blockX, y, blockZ);
                        completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence);
                    }
                }
                if (BlockMutationRequest.PLACE.equals(action)) {
                    if (!request.paperInventoryAuthority()) {
                        consumePlacedItemIfNeeded(player, placementHand, block);
                    } // Paper decrements the actual CraftPlayer inventory and relays its slot correction.
                } else if (BlockMutationRequest.BREAK.equals(action) && !request.paperInventoryAuthority()) {
                    GatewayToolDurability.damageAfterSuccessfulBreak(player, breakTool);
                }
                if (throughPortal && config.portalThroughBlockInteractionRefreshAfterMutation && portalPreviewManager != null) {
                    refreshThroughPortalPreviewAfterMutation(player, action, block, localRefreshPosition, response.snapshot());
                }
                if (!config.playerStatusTitlesEnabled) sendActionBar(player, Component.text("Mesh block " + action.toLowerCase() + (throughPortal ? " routed through portal to " : " routed to ") + owner.shardId()));
                if (throughPortal && config.portalThroughBlockInteractionDebug) {
                    System.out.printf(Locale.ROOT,
                            "[gateway] through-portal %s %s -> %s %d,%d,%d via %s%n",
                            player.getUsername(), action, dimension, blockX, y, blockZ, owner.shardId());
                }
            } catch (Exception e) {
                System.err.printf("[gateway] block %s route to %s failed at %s %d,%d,%d: %s%n",
                        action, owner.shardId(), dimension, blockX, y, blockZ, e.getMessage());
                if (localRefreshPosition != null) {
                    if (throughPortal) {
                        repaintThroughPortalInteractionBlock(player, localRefreshPosition, null, 0L);
                    }
                }
                if (!throughPortal) completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence);
                sendActionBar(player, Component.text("Mesh block action failed: " + owner.shardId()));
            }
        };
        if (throughPortal) executor.submit(mutation);
        else submitOrderedMutation(player, mutation, () -> completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence));
        } catch (RuntimeException e) {
            if (!throughPortal) completeFailedPrediction(player, dimension, localRefreshPosition, clientSequence);
            throw e;
        }
    }

    /** Preserve each player's action order without serializing unrelated players. */
    private void submitOrderedMutation(Player player, Runnable mutation, Runnable onFailure) {
        CompletableFuture<Void> next = mutationTails.compute(player, (ignored, previous) ->
                (previous == null ? CompletableFuture.<Void>completedFuture(null) : previous.handle((value, error) -> (Void) null))
                        .thenRunAsync(mutation, executor));
        next.whenComplete((value, error) -> {
            mutationTails.remove(player, next);
            if (error != null && player.isOnline()) onFailure.run();
        });
    }

    private void completeFailedPrediction(Player player, String dimension, BlockVec position, int clientSequence) {
        dimensionInstances.instance(dimension).scheduleNextTick(inst -> {
            if (!player.isOnline()) return;
            try {
                if (position != null && dimension.equals(playerDimensions.dimension(player))) {
                    int[][] offsets = {{0,0,0},{0,1,0},{0,-1,0},{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
                    for (int[] offset : offsets) {
                        int x = position.blockX() + offset[0], y = position.blockY() + offset[1], z = position.blockZ() + offset[2];
                        if (y < -64 || y > 319) continue;
                        Block current = inst.getBlock(x, y, z, Condition.NONE);
                        player.sendPacket(new BlockChangePacket(new BlockVec(x, y, z), current));
                    }
                }
            } finally { acknowledge(player, clientSequence); }
        });
    }

    private void refreshThroughPortalPreviewAfterMutation(Player player, String action, String blockKey, BlockVec localRefreshPosition, ChunkSnapshot responseSnapshot) {
        if (BlockMutationRequest.INTERACT.equals(action)) {
            // Interactables are block-state flips on the target side. Repainting the exact
            // preview coordinate is much safer than invalidating/restoring the whole portal
            // preview: a full restore briefly exposes the real source-world portal frame or
            // surface, which made buttons/levers appear to flicker or disappear.
            repaintThroughPortalInteractionBlock(player, localRefreshPosition, responseSnapshot, 0L);
            for (long delay : THROUGH_PORTAL_INTERACT_REFRESH_DELAYS_MILLIS) {
                repaintThroughPortalInteractionBlock(player, localRefreshPosition, null, delay);
            }
            if (isButtonBlockKey(blockKey)) {
                // Paper releases buttons later on its own scheduler. Keep repainting the
                // exact mapped preview block through that vanilla release window so the
                // fake through-portal button visually returns to powered=false.
                for (long delay : THROUGH_PORTAL_BUTTON_REFRESH_DELAYS_MILLIS) {
                    repaintThroughPortalInteractionBlock(player, localRefreshPosition, null, delay);
                }
            }
            return;
        }

        if (BlockMutationRequest.PLACE.equals(action) || BlockMutationRequest.BREAK.equals(action)) {
            // Placement and breaking should behave like interactables: repaint only the exact
            // target-backed preview coordinate. Full preview invalidation/restoration briefly
            // re-sent source-world portal/frame blocks and caused the portal surface/frame to
            // flash during through-portal edits.
            repaintThroughPortalInteractionBlock(player, localRefreshPosition, responseSnapshot, 0L);
            for (long delay : THROUGH_PORTAL_PREDICTION_RESTORE_DELAYS_MILLIS) {
                repaintThroughPortalInteractionBlock(player, localRefreshPosition, null, delay);
            }
        }
    }

    private void repaintThroughPortalInteractionBlock(Player player, BlockVec localRefreshPosition, ChunkSnapshot responseSnapshot, long delayMillis) {
        if (player == null || localRefreshPosition == null || portalPreviewManager == null) {
            return;
        }
        Runnable repaint = () -> MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (player.isOnline() && portalPreviewManager != null) {
                portalPreviewManager.repaintInteractionPreviewBlock(player, localRefreshPosition, responseSnapshot);
            }
        });
        if (delayMillis <= 0L) {
            repaint.run();
            return;
        }
        throughPortalRefreshExecutor.schedule(repaint, delayMillis, TimeUnit.MILLISECONDS);
    }

    private boolean isButtonBlockKey(String blockKey) {
        if (blockKey == null) {
            return false;
        }
        String normalized = blockKey.toLowerCase(Locale.ROOT);
        return normalized.endsWith("_button") || normalized.contains("_button[");
    }

    private void scheduleThroughPortalPreviewRefresh(Player player, long delayMillis) {
        if (player == null || !player.isOnline() || portalPreviewManager == null) {
            return;
        }
        Runnable refresh = () -> MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (player.isOnline() && portalPreviewManager != null) {
                portalPreviewManager.invalidateInteractionPreview(player);
                portalPreviewManager.update(player, player.getPosition());
            }
        });
        if (delayMillis <= 0L) {
            refresh.run();
            return;
        }
        throughPortalRefreshExecutor.schedule(refresh, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void restoreThroughPortalPrediction(Player player, BlockVec... positions) {
        if (player == null || positions == null || positions.length == 0) {
            return;
        }
        String sourceDimension = playerDimensions.dimension(player);
        sendThroughPortalPredictionRestore(player, sourceDimension, positions);
        for (long delay : THROUGH_PORTAL_PREDICTION_RESTORE_DELAYS_MILLIS) {
            throughPortalRefreshExecutor.schedule(() -> MinecraftServer.getSchedulerManager().scheduleNextTick(() ->
                    sendThroughPortalPredictionRestore(player, sourceDimension, positions)), delay, TimeUnit.MILLISECONDS);
        }
    }

    private void sendThroughPortalPredictionRestore(Player player, String sourceDimension, BlockVec... positions) {
        if (player == null || !player.isOnline() || positions == null) {
            return;
        }
        if (sourceDimension != null && !sourceDimension.equals(playerDimensions.dimension(player))) {
            return;
        }
        for (BlockVec position : positions) {
            if (position == null) {
                continue;
            }
            resendCurrentBlock(player, position.blockX(), position.blockY(), position.blockZ());
        }
    }

    private boolean beginPrediction(Player player, int clientSequence) {
        PredictionAcknowledgements tracker = predictions.computeIfAbsent(player, ignored -> new PredictionAcknowledgements());
        if (tracker.isFull()) {
            player.kick(Component.text("Too many pending block predictions"));
            return false;
        }
        return tracker.begin(clientSequence);
    }

    private void deferPrediction(Player player, int clientSequence) {
        PredictionAcknowledgements tracker = predictions.get(player);
        if (tracker != null) tracker.defer(clientSequence);
    }

    private void finishSynchronousPrediction(Player player, int clientSequence) {
        PredictionAcknowledgements tracker = predictions.get(player);
        if (tracker != null) tracker.finishSynchronous(clientSequence,
                seq -> player.sendPacket(new AcknowledgeBlockChangePacket(seq)));
    }

    private void acknowledge(Player player, int clientSequence) {
        PredictionAcknowledgements tracker = predictions.get(player);
        if (tracker != null) tracker.complete(clientSequence,
                seq -> player.sendPacket(new AcknowledgeBlockChangePacket(seq)));
    }

    private void applyLocalAndSend(Player player, int blockX, int y, int blockZ, Block block) {
        BlockVec pos = new BlockVec(blockX, y, blockZ);
        player.sendPacket(new BlockChangePacket(pos, block));
        instanceFor(player).scheduleNextTick(inst -> inst.setBlock(blockX, y, blockZ, block));
    }

    private void resendCurrentBlock(Player player, int blockX, int y, int blockZ) {
        Block current = instanceFor(player).getBlock(blockX, y, blockZ, Condition.NONE);
        player.sendPacket(new BlockChangePacket(new BlockVec(blockX, y, blockZ), current));
    }

    private void sendActionBar(Player player, Component message) {
        instanceFor(player).scheduleNextTick(inst -> player.sendActionBar(message));
    }

    @Override
    public void close() {
        blockBreakSessionsByPlayer.clear();
        containerSessionsByInventory.clear();
        containerSessionsByPlayer.clear();
        guiAnimationPoller.close();
        executor.shutdownNow();
        throughPortalRefreshExecutor.shutdownNow();
    }
}
package com.servermesh.gateway.backend;

import com.servermesh.common.player.BackendPlayerInventoryRequest;
import com.servermesh.common.player.BackendPlayerInventoryResponse;
import com.servermesh.common.player.BackendPlayerSessionActivateRequest;
import com.servermesh.common.player.BackendPlayerSessionCloseRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenResponse;
import com.servermesh.common.player.BackendPlayerSessionStatusRequest;
import com.servermesh.common.player.BackendPlayerSessionStatusResponse;
import com.servermesh.common.player.BackendPlayerTeleportRequest;
import com.servermesh.common.player.BackendPlayerStateRequest;
import com.servermesh.common.player.BackendPlayerStateResponse;
import com.servermesh.common.player.PlayerAuthorityRequest;
import com.servermesh.common.player.PlayerInventorySnapshot;
import com.servermesh.common.player.PlayerLifecycleSnapshot;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.chunk.ChunkStreamDiagnostics;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.GatewayPlayerSnapshots;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.ServerFlag;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowButtonPacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCreativeInventoryActionPacket;
import net.minestom.server.network.packet.client.play.ClientHeldItemChangePacket;
import net.minestom.server.network.packet.client.play.ClientNameItemPacket;
import net.minestom.server.network.packet.client.play.ClientPlaceRecipePacket;
import net.minestom.server.network.packet.client.play.ClientPlayerDiggingPacket;
import net.minestom.server.network.packet.client.play.ClientSelectTradePacket;
import net.minestom.server.network.packet.client.play.ClientStatusPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerAbilitiesPacket;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.CloseWindowPacket;
import net.minestom.server.network.packet.server.play.EntityAttributesPacket;
import net.minestom.server.network.packet.server.play.HeldItemChangePacket;
import net.minestom.server.network.packet.server.play.SetCursorItemPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.utils.inventory.PlayerInventoryUtils;

import org.geysermc.mcprotocollib.network.ClientSession;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.protocol.data.game.ClientCommand;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PositionElement;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.GameEvent;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundAwardStatsPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCooldownPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSystemChatPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRemoveMobEffectPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityMotionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundUpdateAttributesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundUpdateMobEffectPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundPlayerAbilitiesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundPlayerPositionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundSetExperiencePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundSetHealthPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundSetHeldSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundGameEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenScreenPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundSetCursorItemPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundSetPlayerInventoryPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatCommandPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundClientCommandPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundPlayerLoadedPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundAcceptTeleportationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosRotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundPlayerInputPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerAbilitiesPacket;

import net.minestom.server.network.packet.client.play.ClientSetBeaconEffectPacket;
import net.minestom.server.network.packet.client.play.ClientRecipeBookSeenRecipePacket;
import net.minestom.server.network.packet.client.play.ClientSetRecipeBookStatePacket;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateRecipesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookAddPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookRemovePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookSettingsPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundPlaceGhostRecipePacket;

import net.minestom.server.network.packet.client.play.ClientWindowSlotStatePacket;
import net.minestom.server.instance.block.Block;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelEventPacket;
import org.geysermc.mcprotocollib.protocol.data.game.level.event.LevelEventType;

import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.network.packet.client.play.ClientPlayerBlockPlacementPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundBlockChangedAckPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockUpdatePacket;
import java.util.function.Consumer;

import com.servermesh.common.blockentity.BlockEntityRequest;
import net.minestom.server.network.packet.server.play.WindowPropertyPacket;
import net.minestom.server.network.packet.server.play.SoundEffectPacket;
import net.minestom.server.network.packet.server.play.WorldEventPacket;
import net.minestom.server.sound.SoundEvent;
import org.geysermc.mcprotocollib.protocol.packet.configuration.clientbound.ClientboundRegistryDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundUpdateTagsPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSoundPacket;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Maintains active and prepared real Paper player sessions.
 *
 * The active private connection is the command/control endpoint for the current
 * authority shard. While the frontend approaches another shard, a second genuine
 * CraftPlayer may be connected there as a frozen standby. The old active session
 * remains alive until the target is protocol-ready, verified by Paper, semantically
 * promoted by the authority router, and explicitly activated. This removes the full
 * Paper login path from the visible border crossing.
 */
public final class BackendPlayerSessionManager implements AutoCloseable, ShardHealthMonitor.Listener {
    private static final long PAPER_INVENTORY_ACTION_SETTLE_MILLIS = 500L;
    private static final long PAPER_INVENTORY_ACTION_QUIET_MILLIS = 25L;
    private static final long PAPER_INVENTORY_ACTION_MAX_WAIT_MILLIS = 750L;
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private volatile ChunkStreamDiagnostics chunkStreamDiagnostics;

    /** Session currently allowed to receive movement, commands, and relay state. */
    private final Map<UUID, BackendSession> sessions = new ConcurrentHashMap<>();
    /** Prepared target or post-handoff candidate waiting to become active. */
    private final Map<UUID, BackendSession> standbySessions = new ConcurrentHashMap<>();
    private final Map<UUID, Pos> lastObservedPositions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> retryNotBeforeMillis = new ConcurrentHashMap<>();
    private final AtomicLong sessionSequence = new AtomicLong();

    private final ExecutorService lifecycleExecutor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "servermesh-backend-player-lifecycle");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "servermesh-backend-player-scheduler");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();

    public BackendPlayerSessionManager(GatewayConfig config,
                                       RegionDirectory directory,
                                       MeshNodeClient shardClient,
                                       ShardHealthMonitor healthMonitor,
                                       AuthorityRouter authorityRouter,
                                       PlayerDimensionManager playerDimensions) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
    }

    public void setChunkStreamDiagnostics(ChunkStreamDiagnostics diagnostics) {
        this.chunkStreamDiagnostics = diagnostics;
    }

    public void playerReady(Player player) {
        if (!enabled() || player == null || !player.isOnline()) return;
        lastObservedPositions.put(player.getUuid(), player.getPosition());
        reconcileAsync(player, player.getPosition(), player.isOnGround(), "player-ready");
    }

    public void playerMoved(Player player, Pos position, boolean onGround) {
        if (!enabled() || player == null || position == null || !player.isOnline()) return;
        UUID playerId = player.getUuid();
        Pos previousObserved = lastObservedPositions.put(playerId, position);
        BackendSession active = sessions.get(playerId);
        String authorityShard = authorityRouter.authorityShardId(playerId);

        if (!supportsBackendSession(authorityShard)) {
            closePlayerSessions(playerId, "authority-shard-has-no-backend-player-capability", true);
            return;
        }

        if (active != null && active.route.shardId().equals(authorityShard) && !active.movementSuppressed.get()) {
            active.latestPosition = position;
            active.latestOnGround = onGround;
            if (active.respawnInProgress.get()) {
                return;
            }
            active.backendPosition = position;
            if (active.ready.get()) sendMovement(active);
            evaluateStandbyPrediction(player, previousObserved, position, onGround, active);
            return;
        }

        BackendSession target = standbySessions.get(playerId);
        if (target != null && target.route.shardId().equals(authorityShard) && !target.closing.get()) {
            target.commitRequested.set(true);
            target.commitRequestedAtMillis = target.commitRequestedAtMillis == 0L
                    ? System.currentTimeMillis() : target.commitRequestedAtMillis;
            commitWhenReady(target, "authority-changed-to-prepared-target");
            return;
        }

        reconcileAsync(player, position, onGround, "authority-or-session-change");
    }

    /**
     * Returns true only when the command was handed to the active real backend player.
     * A false result means the caller may safely use the console-backed compatibility bridge.
     */
    public boolean routeCommand(Player player, String command) {
        if (!enabled() || !config.backendPlayerCommandRoutingEnabled || player == null || command == null) {
            return false;
        }
        BackendSession state = sessions.get(player.getUuid());
        String authorityShard = authorityRouter.authorityShardId(player.getUuid());
        if (!supportsBackendSession(authorityShard)) return false;
        if (state == null || !state.verified.get() || !state.ready.get() || state.closing.get()
                || state.activationInProgress.get() || !state.route.shardId().equals(authorityShard)
                || state.client == null || !state.client.isConnected()) {
            playerReady(player);
            return false;
        }
        String normalized = normalizeCommand(command);
        if (normalized == null) return false;
        try {
            state.client.send(new ServerboundChatCommandPacket(normalized));
            System.out.printf("[gateway] real-backend command player=%s shard=%s session=%s command=/%s sender=BukkitPlayer%n",
                    player.getUsername(), state.route.shardId(), state.sessionId, normalized);
            return true;
        } catch (RuntimeException e) {
            System.err.printf("[gateway] real-backend command send failed player=%s shard=%s: %s%n",
                    player.getUsername(), state.route.shardId(), e.getMessage());
            return false;
        }
    }

    /**
     * Forwards frontend control packets to the active real Paper player.
     *
     * @return true when the packet belongs to a Paper-owned container and must
     *         not be processed by Minestom's local inventory implementation.
     */
    public boolean handleFrontendPacket(Player player, ClientPacket packet) {
        if (!enabled() || player == null || packet == null) return false;
        BackendSession state = sessions.get(player.getUuid());
        if (state == null) return false;
        boolean inventoryAuthority = config.backendPlayerInventoryAuthorityEnabled;
        boolean ownsPaperContainer = config.backendPlayerContainerRelayEnabled
                && state.backendContainerOpen.get();
        boolean controlling = isControllingSession(state) && state.verified.get() && state.ready.get()
                && !state.closing.get() && !state.activationInProgress.get()
                && state.client != null && state.client.isConnected();
        if (!controlling || state.respawnInProgress.get()) {
            // During prepared handoff or native Paper respawn, stale inventory
            // actions must never fall through to Minestom and mutate a second copy.
            // Lifecycle commands are also consumed while Paper authority is not
            // available; otherwise a repeated respawn could run locally a second
            // time without the authoritative CraftPlayer processing it.
            return (config.backendPlayerLifecycleAuthorityEnabled && packet instanceof ClientStatusPacket)
                    || (ownsPaperContainer && isPaperContainerClientPacket(packet))
                    || (inventoryAuthority && isPaperPlayerInventoryClientPacket(packet));
        }

        if (config.backendPlayerLifecycleAuthorityEnabled && packet instanceof ClientStatusPacket statusPacket) {
            ClientCommand command = backendClientCommand(statusPacket.action());
            if (command == null) {
                // MCProtocolLib 1.21.7-1 only exposes RESPAWN and STATS. Let
                // Minestom handle newer frontend-only client commands locally.
                return false;
            }

            boolean respawn = statusPacket.action() == ClientStatusPacket.Action.PERFORM_RESPAWN;
            if (respawn && !state.respawnInProgress.compareAndSet(false, true)) {
                // Consume repeated clicks while the authoritative Paper player is
                // already respawning. They must not reach either side twice.
                return true;
            }

            try {
                state.client.send(new ServerboundClientCommandPacket(command));
            } catch (RuntimeException e) {
                if (respawn) state.respawnInProgress.set(false);
                System.err.printf("[gateway] backend client-command send failed player=%s shard=%s action=%s command=%s: %s%n",
                        player.getUsername(), state.route.shardId(), statusPacket.action(), command, rootMessage(e));
                // Fail closed for respawn. A local-only Minestom respawn would
                // leave the authoritative CraftPlayer dead and split lifecycle state.
                return respawn;
            }

            if (respawn) {
                scheduler.schedule(() -> handleRespawnSettleTimeout(state), 5000L, TimeUnit.MILLISECONDS);
                System.out.printf("[gateway] Paper-owned respawn requested player=%s shard=%s session=%s backendCommand=%s%n",
                        player.getUsername(), state.route.shardId(), state.sessionId, command);
                // Minestom must also process the public client's respawn command
                // so the one public connection leaves its death screen. Paper's
                // authoritative teleport then moves it to the bed/spawn location.
                return false;
            }
            return statusPacket.action() == ClientStatusPacket.Action.REQUEST_STATS;
        }

        if (packet instanceof ClientPlayerAbilitiesPacket abilitiesPacket) {
            boolean flying = (abilitiesPacket.flags() & 0x02) != 0;
            try {
                state.client.send(new ServerboundPlayerAbilitiesPacket(flying));
            } catch (RuntimeException e) {
                System.err.printf("[gateway] backend abilities send failed player=%s shard=%s: %s%n",
                        player.getUsername(), state.route.shardId(), e.getMessage());
            }
            return false;
        }

        try {
            if (inventoryAuthority && packet instanceof ClientPlayerDiggingPacket diggingPacket
                    && isPaperInventoryDropPacket(diggingPacket)) {
                state.client.send(PaperContainerPacketBridge.toBackend(diggingPacket));
                state.lastPaperInventoryActionNanos.set(System.nanoTime());
                System.out.printf("[gateway] Paper-owned item drop forwarded player=%s shard=%s session=%s action=%s%n",
                        player.getUsername(), state.route.shardId(), state.sessionId, diggingPacket.status());
                return true;
            }

            if (inventoryAuthority && packet instanceof ClientHeldItemChangePacket heldPacket) {
                int slot = heldPacket.slot();
                if (slot >= 0 && slot <= 8) {
                    state.client.send(PaperContainerPacketBridge.toBackend(heldPacket));
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        if (player.isOnline()) player.refreshHeldSlot((byte) slot);
                    });
                }
                return true;
            }

            if (packet instanceof ClientClickWindowPacket clickPacket) {
                if (ownsPaperContainer) {
                    if (clickPacket.windowId() == state.backendContainerId) {
                        sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(clickPacket));
                    }
                    return true;
                }
                if (inventoryAuthority) {
                    if (clickPacket.windowId() == 0) {
                        sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(clickPacket));
                    }
                    return true;
                }
            }

            if (packet instanceof ClientCloseWindowPacket closePacket) {
                if (ownsPaperContainer) {
                    if (closePacket.windowId() == state.backendContainerId) {
                        state.client.send(PaperContainerPacketBridge.toBackend(closePacket));
                        scheduleFrontendContainerCloseSettle(state);
                    }
                    return true;
                }
                if (inventoryAuthority) {
                    if (closePacket.windowId() == 0) {
                        state.client.send(PaperContainerPacketBridge.toBackend(closePacket));
                    }
                    return true;
                }
            }

            if (inventoryAuthority && packet instanceof ClientCreativeInventoryActionPacket creativePacket) {
                sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(creativePacket));
                return true;
            }

            if (inventoryAuthority && packet instanceof ClientSetRecipeBookStatePacket settingsPacket) {
                state.client.send(PaperContainerPacketBridge.toBackend(settingsPacket));
                return true;
            }
            if (inventoryAuthority && packet instanceof ClientRecipeBookSeenRecipePacket seenPacket) {
                synchronized (state.recipes) {
                    if (state.recipes.knowsRecipe(seenPacket.index()))
                        state.client.send(PaperContainerPacketBridge.toBackend(seenPacket));
                }
                return true;
            }
            if (inventoryAuthority && packet instanceof ClientSetBeaconEffectPacket beaconPacket) {
                if (ownsPaperContainer && state.backendContainerType == ContainerType.BEACON.ordinal())
                    sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(beaconPacket));
                return true;
            }

            if (packet instanceof ClientPlaceRecipePacket recipePacket) {
                int windowId = Byte.toUnsignedInt(recipePacket.windowId());
                if (ownsPaperContainer && windowId == state.backendContainerId) {
                    forwardKnownRecipe(state, recipePacket);
                    return true;
                }
                if (inventoryAuthority && windowId == 0) {
                    forwardKnownRecipe(state, recipePacket);
                    return true;
                }
                if (ownsPaperContainer || inventoryAuthority) return true;
            }

            if (inventoryAuthority && packet instanceof ClientWindowSlotStatePacket slotPacket) {
                if (ownsPaperContainer && state.backendContainerType == ContainerType.CRAFTER_3x3.ordinal()
                        && slotPacket.windowId() == state.backendContainerId
                        && slotPacket.slot() >= 0 && slotPacket.slot() < 9) {
                    sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(slotPacket));
                    System.out.printf("[gateway] native crafter toggle player=%s window=%d slot=%d enabled=%s%n",
                            player.getUsername(), slotPacket.windowId(), slotPacket.slot(), slotPacket.newState());
                    scheduleCrafterReadback(state, "toggle");
                }
                return true;
            }

            if (!ownsPaperContainer) return false;
            if (packet instanceof ClientClickWindowButtonPacket buttonPacket) {
                if (buttonPacket.windowId() == state.backendContainerId) {
                    synchronized (state.recipes) {
                        if (state.backendContainerType != ContainerType.STONECUTTER.ordinal() || state.recipes.catalogueReady())
                            sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(buttonPacket));
                    }
                }
                return true;
            }
            if (packet instanceof ClientNameItemPacket namePacket) {
                if (state.backendContainerType == ContainerType.ANVIL.ordinal())
                    sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(namePacket));
                return true;
            }
            if (packet instanceof ClientSelectTradePacket) {
                // Merchant selection remains outside v0.2.4. Keep Paper ownership
                // and block Minestom from processing a shadow menu.
                return true;
            }
        } catch (RuntimeException e) {
            System.err.printf("[gateway] Paper inventory packet forward failed player=%s shard=%s session=%s window=%d packet=%s: %s%n",
                    player.getUsername(), state.route.shardId(), state.sessionId, state.backendContainerId,
                    packet.getClass().getSimpleName(), rootMessage(e));
            if (ownsPaperContainer) closeBackendContainer(state, "inventory-forward-failed", true, true);
            return true;
        }
        return false;
    }

    private BackendSession nativeUseSession(Player player, String ownerShard) {
        if (player == null || ownerShard == null || !config.backendPlayerContainerRelayEnabled) return null;
        if (!ownerShard.equals(paperInventoryAuthorityShard(player.getUuid()))) return null;
        BackendSession state = sessions.get(player.getUuid());
        if (state == null || !ownerShard.equals(state.route.shardId())
                || !isControllingSession(state) || !state.verified.get() || !state.ready.get()
                || state.closing.get() || state.activationInProgress.get() || state.respawnInProgress.get()
                || state.movementSuppressed.get() || !state.dimension.equals(playerDimensions.dimension(player))
                || !healthMonitor.isOnline(ownerShard) || state.client == null || !state.client.isConnected()) return null;
        return state;
    }

    /** Open the actual local Paper menu using the original vanilla use-on packet. */
    public boolean openNativeContainer(Player player, String ownerShard, ClientPlayerBlockPlacementPacket packet) {
        BackendSession state = nativeUseSession(player, ownerShard);
        if (state == null || packet == null) return false;
        try {
            state.lastNativeMenuBlock = packet.blockPosition().asBlockVec();
            state.lastNativeMenuUseNanos = System.nanoTime();
            sendCurrentInput(state);
            sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(packet));
            System.out.printf("[gateway] native Paper container use forwarded player=%s shard=%s position=%s sequence=%d%n",
                    player.getUsername(), ownerShard, packet.blockPosition(), packet.sequence());
            return true;
        } catch (RuntimeException e) {
            state.lastNativeMenuBlock = null;
            System.err.printf("[gateway] native Paper container use failed player=%s shard=%s: %s%n",
                    player.getUsername(), ownerShard, rootMessage(e));
            return false;
        }
    }

    private record PendingNativeUse(Consumer<Boolean> completion) {}

    /** Keep the public prediction pending until the native Paper connection acknowledges it. */
    public boolean sendNativeBlockUse(Player player, String ownerShard, ClientPlayerBlockPlacementPacket packet,
                                      Consumer<Boolean> completion) {
        BackendSession state = nativeUseSession(player, ownerShard);
        if (state == null || packet == null || state.pendingNativeUses.size() >= 128) return false;
        PendingNativeUse pending = new PendingNativeUse(completion);
        int sequence = packet.sequence();
        if (state.pendingNativeUses.putIfAbsent(sequence, pending) != null) return false;
        try {
            sendCurrentInput(state);
            sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(packet));
            scheduler.schedule(() -> {
                if (state.pendingNativeUses.remove(sequence, pending)) pending.completion().accept(false);
            }, 2000, TimeUnit.MILLISECONDS);
            return true;
        } catch (RuntimeException e) {
            state.pendingNativeUses.remove(sequence, pending);
            System.err.printf("[gateway] native Paper block use failed player=%s shard=%s: %s%n",
                    player.getUsername(), ownerShard, rootMessage(e));
            return false;
        }
    }

    private boolean handleNativeUseResponse(BackendSession state, Packet packet) {
        // Native ACK only marks processing complete. The versioned readback
        // performed by the router supplies the client-facing state, so never
        // mix unversioned private-session corrections into that stream.
        if (packet instanceof ClientboundBlockUpdatePacket) return true;
        if (packet instanceof ClientboundBlockChangedAckPacket ack) {
            for (var entry : state.pendingNativeUses.headMap(ack.getSequence(), true).entrySet()) {
                if (state.pendingNativeUses.remove(entry.getKey(), entry.getValue())) {
                    entry.getValue().completion().accept(canRelayEnvironment(state));
                }
            }
            return true;
        }
        return false;
    }

    private void sendTrackedInventoryAction(BackendSession state, Packet packet) {
        state.lastPaperInventoryActionNanos.set(System.nanoTime());
        state.client.send(packet);
    }

    private static boolean isPaperContainerClientPacket(ClientPacket packet) {
        return packet instanceof ClientClickWindowPacket
                || packet instanceof ClientCloseWindowPacket
                || packet instanceof ClientClickWindowButtonPacket
                || packet instanceof ClientPlaceRecipePacket
                || packet instanceof ClientNameItemPacket
                || packet instanceof ClientCreativeInventoryActionPacket
                || packet instanceof ClientSelectTradePacket
                || packet instanceof ClientSetBeaconEffectPacket
                || packet instanceof ClientWindowSlotStatePacket;
    }

    private static boolean isPaperPlayerInventoryClientPacket(ClientPacket packet) {
        if (packet instanceof ClientPlayerDiggingPacket diggingPacket
                && isPaperInventoryDropPacket(diggingPacket)) return true;
        if (packet instanceof ClientHeldItemChangePacket
                || packet instanceof ClientCreativeInventoryActionPacket
                || packet instanceof ClientRecipeBookSeenRecipePacket
                || packet instanceof ClientSetRecipeBookStatePacket
                || packet instanceof ClientSetBeaconEffectPacket
                || packet instanceof ClientWindowSlotStatePacket) return true;
        if (packet instanceof ClientClickWindowPacket click) return click.windowId() == 0;
        if (packet instanceof ClientCloseWindowPacket close) return close.windowId() == 0;
        return packet instanceof ClientPlaceRecipePacket recipe
                && Byte.toUnsignedInt(recipe.windowId()) == 0;
    }

    private static boolean isPaperInventoryDropPacket(ClientPlayerDiggingPacket packet) {
        return packet.status() == ClientPlayerDiggingPacket.Status.DROP_ITEM
                || packet.status() == ClientPlayerDiggingPacket.Status.DROP_ITEM_STACK;
    }

    /**
     * Returns true while this player has a real Paper session participating in
     * Paper-owned inventory authority. The answer deliberately remains true
     * during preparation, activation, and retirement so gateway-side pickup
     * fallback cannot mutate a second inventory copy mid-handoff.
     */
    /** Return the currently connected Paper inventory authority shard, or null. */
    public String paperInventoryAuthorityShard(UUID playerId) {
        if (!enabled() || !config.backendPlayerInventoryAuthorityEnabled || playerId == null) return null;
        BackendSession active = sessions.get(playerId);
        if (active == null || active.closing.get() || !active.verified.get() || !active.ready.get()
                || active.activationInProgress.get() || !isControllingSession(active)
                || active.client == null || !active.client.isConnected()) return null;
        return active.route.shardId();
    }

    public boolean hasPaperInventoryAuthority(UUID playerId) {
        if (!enabled() || !config.backendPlayerInventoryAuthorityEnabled || playerId == null) return false;
        return sessions.containsKey(playerId) || standbySessions.containsKey(playerId);
    }

    public void playerLeft(Player player) {
        if (player == null) return;
        UUID playerId = player.getUuid();
        retryNotBeforeMillis.remove(playerId);
        lastObservedPositions.remove(playerId);
        closePlayerSessions(playerId, "frontend-player-disconnected", true);
    }

    public Optional<String> activeShard(UUID playerId) {
        BackendSession state = sessions.get(playerId);
        return state == null || !state.ready.get() ? Optional.empty() : Optional.of(state.route.shardId());
    }

    /** The desired authority requires a real backend, not merely a prepared standby. */
    public boolean requiresReadyBackend(UUID playerId, String desiredShard) {
        return enabled() && supportsBackendSession(desiredShard)
                && !(isVerified(playerId) && activeShard(playerId).filter(desiredShard::equals).isPresent());
    }

    public boolean isReady(UUID playerId) {
        BackendSession state = sessions.get(playerId);
        return state != null && state.ready.get() && !state.activationInProgress.get()
                && state.client != null && state.client.isConnected();
    }

    public boolean isVerified(UUID playerId) {
        BackendSession state = sessions.get(playerId);
        return state != null && state.verified.get() && state.ready.get()
                && !state.closing.get() && !state.activationInProgress.get()
                && state.client != null && state.client.isConnected();
    }

    public boolean hasPaperLifecycleAuthority(UUID playerId) {
        return config.backendPlayerLifecycleAuthorityEnabled && isVerified(playerId);
    }

    /**
     * Arms the gateway-resolved bed/world-spawn position for Paper-owned respawn.
     * A target on another shard prepares a real standby player. A target on the
     * active shard is applied through an authoritative Paper API teleport after
     * the native respawn packet has recreated the CraftPlayer.
     *
     * @return true when the resolved mesh respawn target was accepted.
     */
    public boolean beginPaperRespawnTarget(Player player, Pos respawnPosition) {
        if (!enabled() || !config.backendPlayerLifecycleAuthorityEnabled
                || player == null || respawnPosition == null || !player.isOnline()) {
            return false;
        }
        BackendSession source = sessions.get(player.getUuid());
        if (source == null || !isControllingSession(source) || !source.verified.get()
                || source.closing.get() || source.client == null || !source.client.isConnected()) {
            return false;
        }

        ShardRoute targetRoute;
        try {
            targetRoute = directory.ownerForBlock(source.dimension, respawnPosition.x(), respawnPosition.z());
        } catch (RuntimeException e) {
            System.err.printf("[gateway] Paper respawn target route failed player=%s position=%.2f,%.2f,%.2f: %s%n",
                    player.getUsername(), respawnPosition.x(), respawnPosition.y(), respawnPosition.z(), rootMessage(e));
            return false;
        }
        boolean sameShard = targetRoute.shardId().equals(source.route.shardId());
        if (!sameShard && (!supportsBackendSession(targetRoute.shardId()) || !healthMonitor.isOnline(targetRoute.shardId()))) {
            System.err.printf("[gateway] Paper cross-shard respawn target unavailable player=%s source=%s target=%s%n",
                    player.getUsername(), source.route.shardId(), targetRoute.shardId());
            return false;
        }

        source.pendingRespawnTarget = respawnPosition;
        source.pendingRespawnTargetShardId = targetRoute.shardId();
        source.respawnFallbackTarget = null;
        source.preRespawnPosition = source.latestPosition == null ? player.getPosition() : source.latestPosition;
        source.respawnSourceSettled.set(false);
        source.respawnExtendedTimeoutScheduled.set(false);
        source.sameShardRespawnTeleportRequested.set(false);
        source.respawnInProgress.set(true);
        lastObservedPositions.put(player.getUuid(), respawnPosition);

        if (sameShard) {
            System.out.printf("[gateway] Paper same-shard respawn target armed player=%s shard=%s session=%s position=%.2f,%.2f,%.2f%n",
                    player.getUsername(), source.route.shardId(), source.sessionId,
                    respawnPosition.x(), respawnPosition.y(), respawnPosition.z());
            return true;
        }

        BackendSession existing = standbySessions.get(player.getUuid());
        if (existing != null && existing.admittedStandby
                && existing.route.shardId().equals(targetRoute.shardId())
                && !existing.closing.get() && !existing.commitRequested.get() && !existing.commitStarted.get()) {
            existing.respawnTransferTarget = true;
            existing.respawnTransferPosition = respawnPosition;
            existing.preparedFromShardId = source.route.shardId();
            if (existing.verified.get() && existing.ready.get()) {
                commitRespawnTargetWhenReady(existing);
            }
            System.out.printf("[gateway] Paper cross-shard respawn reused prepared target player=%s source=%s target=%s session=%s position=%.2f,%.2f,%.2f%n",
                    player.getUsername(), source.route.shardId(), targetRoute.shardId(), existing.sessionId,
                    respawnPosition.x(), respawnPosition.y(), respawnPosition.z());
            return true;
        }
        if (existing != null && standbySessions.remove(player.getUuid(), existing)) {
            closeState(existing, "replaced-by-respawn-target-" + targetRoute.shardId(), true);
        }

        BackendSession target = newSession(player, targetRoute, source.dimension, respawnPosition, true, true, false);
        target.respawnTransferTarget = true;
        target.respawnTransferPosition = respawnPosition;
        target.preparedFromShardId = source.route.shardId();
        target.lastCandidateSeenMillis = System.currentTimeMillis();
        standbySessions.put(player.getUuid(), target);
        lifecycleExecutor.submit(() -> prepareAndConnectStandby(target));
        System.out.printf("[gateway] Paper cross-shard respawn preparing target player=%s source=%s target=%s session=%s position=%.2f,%.2f,%.2f%n",
                player.getUsername(), source.route.shardId(), targetRoute.shardId(), target.sessionId,
                respawnPosition.x(), respawnPosition.y(), respawnPosition.z());
        return true;
    }

    /**
     * Blocks stale frontend movement while an active Paper/plugin teleport is being applied.
     * The first client movement close to the Paper target releases the barrier.
     */
    public boolean shouldSuppressFrontendMovement(Player player, Pos next) {
        if (player == null || next == null) return false;
        BackendSession state = sessions.get(player.getUuid());
        if (state == null || !isControllingSession(state)) return false;
        if (state.respawnInProgress.get() && state.pendingRespawnTarget != null
                && !state.route.shardId().equals(state.pendingRespawnTargetShardId)) {
            // The public connection may already be positioned at the mesh-wide bed
            // while the target CraftPlayer is still being prepared. Do not let an
            // ordinary movement event start a second border handoff in this window.
            return true;
        }
        if (!state.movementSuppressed.get()) return false;
        Pos target = state.pendingTeleportTarget;
        if (target == null) {
            state.movementSuppressed.set(false);
            return false;
        }
        double tolerance = Math.max(0.25D, config.backendPlayerTeleportAcceptToleranceBlocks);
        if (distanceSquared(next, target) <= tolerance * tolerance) {
            state.latestPosition = next;
            state.backendPosition = next;
            state.pendingTeleportTarget = null;
            state.movementSuppressed.set(false);
            state.latestOnGround = player.isOnGround();
            System.out.printf("[gateway] backend teleport movement barrier released player=%s shard=%s session=%s pos=%.2f,%.2f,%.2f%n",
                    player.getUsername(), state.route.shardId(), state.sessionId, next.x(), next.y(), next.z());
            return false;
        }
        long now = System.currentTimeMillis();
        if (now >= state.teleportBarrierDeadlineMillis) {
            if (state.teleportReapplyCount < 2) {
                state.teleportReapplyCount++;
                state.teleportBarrierDeadlineMillis = now + Math.max(1000L, config.backendPlayerTeleportMovementHoldMillis);
                scheduleFrontendTeleport(state, target, "barrier-reapply-" + state.teleportReapplyCount, false, null);
            } else {
                state.pendingTeleportTarget = null;
                state.movementSuppressed.set(false);
                failConnect(state, "frontend did not converge on the Paper teleport target");
            }
        }
        return true;
    }

    @Override
    public void shardBecameUnavailable(ShardRoute shard, String stateName) {
        if (shard == null) return;
        for (BackendSession state : sessions.values()) {
            if (state.route.shardId().equals(shard.shardId()) && sessions.remove(state.playerId, state)) {
                closeState(state, "authority-shard-" + stateName, false);
            }
        }
        for (BackendSession state : standbySessions.values()) {
            if (state.route.shardId().equals(shard.shardId()) && standbySessions.remove(state.playerId, state)) {
                closeState(state, "standby-shard-" + stateName, false);
            }
        }
    }

    @Override
    public void shardBecameOnline(ShardRoute shard, boolean initial) {
        if (!enabled() || shard == null || !supportsBackendSession(shard.shardId())) return;
        scheduler.schedule(() -> {
            if (closed.get()) return;
            for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
                if (shard.shardId().equals(authorityRouter.authorityShardId(player.getUuid()))) {
                    reconcileAsync(player, player.getPosition(), player.isOnGround(),
                            initial ? "initial-shard-online" : "authority-shard-recovered");
                }
            }
        }, Math.max(0L, config.backendPlayerReconnectDelayMillis), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (BackendSession state : sessions.values()) closeState(state, "gateway-shutdown", true);
        for (BackendSession state : standbySessions.values()) closeState(state, "gateway-shutdown", true);
        sessions.clear();
        standbySessions.clear();
        lastObservedPositions.clear();
        retryNotBeforeMillis.clear();
        scheduler.shutdownNow();
        lifecycleExecutor.shutdownNow();
    }

    private void reconcileAsync(Player player, Pos position, boolean onGround, String reason) {
        if (closed.get() || !enabled() || player == null || !player.isOnline()) return;
        UUID playerId = player.getUuid();
        long retryAt = retryNotBeforeMillis.getOrDefault(playerId, 0L);
        if (System.currentTimeMillis() < retryAt) return;
        String authorityShardId = authorityRouter.authorityShardId(playerId);
        if (authorityShardId == null || authorityShardId.isBlank() || !supportsBackendSession(authorityShardId)
                || !healthMonitor.isOnline(authorityShardId)) {
            return;
        }
        String dimension = playerDimensions.dimension(player);
        Optional<ShardRoute> routeOptional = directory.byId(dimension, authorityShardId);
        if (routeOptional.isEmpty()) {
            System.err.printf("[gateway] real-backend session cannot resolve authority route player=%s dimension=%s shard=%s%n",
                    player.getUsername(), dimension, authorityShardId);
            return;
        }
        ShardRoute route = routeOptional.get();
        BackendSession active = sessions.get(playerId);
        if (active != null && active.route.shardId().equals(route.shardId()) && !active.closing.get()) {
            if (!active.movementSuppressed.get()) {
                active.latestPosition = position;
                active.backendPosition = position;
                active.latestOnGround = onGround;
                if (active.ready.get()) sendMovement(active);
            }
            return;
        }

        BackendSession standby = standbySessions.get(playerId);
        if (standby != null && standby.route.shardId().equals(route.shardId()) && !standby.closing.get()) {
            standby.commitRequested.set(true);
            standby.commitRequestedAtMillis = standby.commitRequestedAtMillis == 0L
                    ? System.currentTimeMillis() : standby.commitRequestedAtMillis;
            commitWhenReady(standby, reason);
            return;
        }

        if (active == null) {
            BackendSession replacement = newSession(player, route, dimension, position, onGround, false, false);
            BackendSession raced = sessions.putIfAbsent(playerId, replacement);
            if (raced == null) {
                lifecycleExecutor.submit(() -> connect(replacement, reason));
            }
            return;
        }

        // Authority has already moved, but no prepared target survived. Keep the old Paper
        // connection alive while a target-authority candidate logs in, then switch atomically.
        Pos candidatePosition = clampInside(route.bounds(), position.x(), position.y(), position.z(),
                position.yaw(), position.pitch());
        BackendSession candidate = newSession(player, route, dimension, candidatePosition, onGround, false, true);
        BackendSession previousCandidate = standbySessions.put(playerId, candidate);
        if (previousCandidate != null) closeState(previousCandidate, "replaced-by-authority-candidate", true);
        candidate.commitRequestedAtMillis = System.currentTimeMillis();
        lifecycleExecutor.submit(() -> connect(candidate, reason + "-target-candidate"));
    }

    private BackendSession newSession(Player player,
                                      ShardRoute route,
                                      String dimension,
                                      Pos position,
                                      boolean onGround,
                                      boolean admittedStandby,
                                      boolean commitRequested) {
        String sessionId = "paper-" + player.getUuid() + "-" + sessionSequence.incrementAndGet()
                + "-" + System.currentTimeMillis();
        BackendSession state = new BackendSession(player, route, dimension, sessionId, position, onGround,
                admittedStandby);
        state.commitRequested.set(commitRequested);
        return state;
    }

    private void evaluateStandbyPrediction(Player player,
                                           Pos previous,
                                           Pos position,
                                           boolean onGround,
                                           BackendSession active) {
        if (previous == null || active == null || !active.ready.get() || !active.verified.get()
                || active.closing.get() || active.activationInProgress.get()) {
            cleanupIdleStandby(player, position, null);
            return;
        }
        double dx = position.x() - previous.x();
        double dz = position.z() - previous.z();
        double movement = Math.hypot(dx, dz);
        double minimum = Math.max(0.0001D, config.backendPlayerStandbyPredictionMinMovementBlocks);
        if (movement < minimum) {
            cleanupIdleStandby(player, position, null);
            return;
        }
        double lookAhead = Math.max(0.0D, config.backendPlayerStandbyPreconnectDistanceBlocks);
        if (lookAhead <= 0.0D) {
            cleanupIdleStandby(player, position, null);
            return;
        }
        double projectedX = position.x() + (dx / movement) * lookAhead;
        double projectedZ = position.z() + (dz / movement) * lookAhead;
        String dimension = playerDimensions.dimension(player);
        ShardRoute candidate = directory.ownerForBlock(dimension, projectedX, projectedZ);
        String authorityShard = authorityRouter.authorityShardId(player.getUuid());
        if (candidate.shardId().equals(authorityShard)
                || !supportsBackendSession(candidate.shardId())
                || !healthMonitor.isOnline(candidate.shardId())) {
            cleanupIdleStandby(player, position, null);
            return;
        }

        BackendSession existing = standbySessions.get(player.getUuid());
        long now = System.currentTimeMillis();
        if (existing != null && existing.route.shardId().equals(candidate.shardId()) && !existing.closing.get()) {
            existing.lastCandidateSeenMillis = now;
            return;
        }
        if (existing != null && standbySessions.remove(player.getUuid(), existing)) {
            closeState(existing, "standby-target-changed-to-" + candidate.shardId(), true);
        }

        Pos preparedPosition = clampInside(candidate.bounds(), projectedX, position.y(), projectedZ,
                position.yaw(), position.pitch());
        BackendSession standby = newSession(player, candidate, dimension, preparedPosition, onGround, true, false);
        standby.lastCandidateSeenMillis = now;
        standby.preparedFromShardId = authorityShard == null ? "" : authorityShard;
        standbySessions.put(player.getUuid(), standby);
        lifecycleExecutor.submit(() -> prepareAndConnectStandby(standby));
    }

    private void cleanupIdleStandby(Player player, Pos position, String keepShardId) {
        BackendSession standby = standbySessions.get(player.getUuid());
        if (standby == null || standby.commitRequested.get() || standby.closing.get()
                || standby.respawnTransferTarget) return;
        if (keepShardId != null && keepShardId.equals(standby.route.shardId())) return;
        long now = System.currentTimeMillis();
        long idle = Math.max(500L, config.backendPlayerStandbyIdleTimeoutMillis);
        double release = Math.max(config.backendPlayerStandbyPreconnectDistanceBlocks,
                config.backendPlayerStandbyReleaseDistanceBlocks);
        boolean stale = now - standby.lastCandidateSeenMillis >= idle;
        boolean far = distanceToBounds(standby.route.bounds(), position.x(), position.z()) > release;
        if ((stale || far) && standbySessions.remove(player.getUuid(), standby)) {
            closeState(standby, stale ? "standby-idle-timeout" : "standby-left-border-zone", true);
        }
    }

    private void prepareAndConnectStandby(BackendSession state) {
        if (!isStandbySession(state) || state.closing.get() || !state.frontend.isOnline()) return;
        try {
            long sequence = authorityRouter.currentInputSequence(state.playerId);
            PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(
                    state.frontend,
                    state.latestPosition,
                    state.latestOnGround,
                    sequence,
                    state.route.shardId(),
                    state.dimension
            );
            String transferId = "backend-standby-" + state.playerId + "-" + System.currentTimeMillis();
            state.preparationTransferId = transferId;
            Ack prepared = shardClient.preparePlayerImport(state.route, new PlayerAuthorityRequest(
                    state.playerId,
                    transferId,
                    state.preparedFromShardId,
                    state.route.shardId(),
                    snapshot,
                    "backend-player-standby-preconnect"
            ));
            if (!prepared.ok()) {
                failConnect(state, "target shard rejected backend standby preparation: " + prepared.message());
                return;
            }
            connect(state, "predicted-border-standby");
        } catch (Exception e) {
            failConnect(state, "backend standby preparation failed: " + rootMessage(e));
        }
    }

    private void connect(BackendSession state, String reason) {
        if (!isTracked(state) || state.closing.get() || !state.frontend.isOnline()) return;
        try {
            long sequence = authorityRouter.currentInputSequence(state.playerId);
            PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(
                    state.frontend,
                    state.latestPosition,
                    state.latestOnGround,
                    sequence,
                    state.route.shardId(),
                    state.dimension
            );
            if (!state.respawnTransferTarget
                    && config.backendPlayerInventoryTransferEnabled && state.preparedInventory == null) {
                state.preparedInventory = captureSourceInventory(state, "backend-open");
            }
            if (!state.respawnTransferTarget
                    && config.backendPlayerLifecycleTransferEnabled && state.preparedLifecycleState == null) {
                state.preparedLifecycleState = captureSourceLifecycleState(state, "backend-open");
            }
            SkinData skin = readSkin(state.frontend);
            BackendPlayerSessionOpenRequest request = new BackendPlayerSessionOpenRequest(
                    state.playerId,
                    state.sessionId,
                    snapshot,
                    skin.textures(),
                    skin.signature(),
                    System.currentTimeMillis(),
                    state.admittedStandby,
                    state.preparedInventory,
                    state.preparedLifecycleState
            );
            BackendPlayerSessionOpenResponse response = shardClient.openBackendPlayerSession(state.route, request);
            if (!response.ok()) {
                failConnect(state, "Paper rejected backend session: " + response.message());
                return;
            }
            if (!state.sessionId.equals(response.sessionId()) || !state.playerId.equals(response.playerId())) {
                failConnect(state, "Paper returned mismatched backend session identity");
                return;
            }
            // The public client can disconnect while the RPC is in flight.
            // closeState may already have sent its close RPC before this ticket
            // was issued. Revoke this exact late session instead of logging in.
            if (backendOpenCancelled(state)) {
                revokeLateBackendOpen(state);
                return;
            }
            if (response.host().isBlank() || response.port() <= 0 || response.loginUsername().isBlank()) {
                failConnect(state, "Paper returned incomplete backend connection details");
                return;
            }
            if (response.expiresAtMillis() > 0L && response.expiresAtMillis() <= System.currentTimeMillis()) {
                failConnect(state, "Paper backend login ticket expired before connection");
                return;
            }
            state.openResponse = response;
            MinecraftProtocol protocol = new MinecraftProtocol(response.loginUsername());
            ClientSession client = ClientNetworkSessionFactory.factory()
                    .setRemoteSocketAddress(new InetSocketAddress(response.host(), response.port()))
                    .setProtocol(protocol)
                    .create();
            state.client = client;
            client.addListener(new BackendSessionListener(state));
            if (backendOpenCancelled(state)) {
                revokeLateBackendOpen(state);
                return;
            }
            System.out.printf("[gateway] opening real backend Paper player player=%s uuid=%s shard=%s session=%s standby=%s endpoint=%s:%d reason=%s%n",
                    state.frontend.getUsername(), state.playerId, state.route.shardId(), state.sessionId,
                    state.admittedStandby, response.host(), response.port(), reason);
            client.connect(false);
            scheduler.schedule(() -> enforceConnectTimeout(state),
                    Math.max(2000L, config.backendPlayerConnectTimeoutMillis), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            failConnect(state, "backend connection setup failed: " + rootMessage(e));
        }
    }

    private boolean backendOpenCancelled(BackendSession state) {
        return closed.get() || !isTracked(state) || state.closing.get() || !state.frontend.isOnline();
    }

    private void revokeLateBackendOpen(BackendSession state) {
        try {
            shardClient.closeBackendPlayerSession(state.route,
                    new BackendPlayerSessionCloseRequest(state.playerId, state.sessionId, "cancelled-backend-open"));
        } catch (Exception e) {
            System.err.printf("[gateway] cancelled backend open cleanup failed shard=%s session=%s: %s%n",
                    state.route.shardId(), state.sessionId, rootMessage(e));
        }
    }

    private PlayerInventorySnapshot captureSourceInventory(BackendSession target, String phase) {
        BackendSession source = sessions.get(target.playerId);
        if (source == null || source == target || source.closing.get()
                || source.client == null || !source.client.isConnected() || !source.verified.get()) {
            return null;
        }
        boolean closeOpenContainer = "handoff-activate".equals(phase);
        if (closeOpenContainer) {
            closeBackendContainer(source, "inventory-handoff-freeze", true, true);
            awaitPendingPaperInventoryAction(source);
        }
        try {
            BackendPlayerInventoryResponse response = shardClient.backendPlayerInventory(source.route,
                    new BackendPlayerInventoryRequest(source.playerId, source.sessionId, closeOpenContainer));
            if (!response.ok() || response.inventory() == null
                    || !source.playerId.equals(response.playerId())
                    || !source.sessionId.equals(response.sessionId())) {
                System.err.printf("[gateway] Paper inventory export rejected player=%s source=%s target=%s phase=%s message=%s%n",
                        target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase,
                        response.message());
                return null;
            }
            PlayerInventorySnapshot inventory = response.inventory();
            System.out.printf("[gateway] Paper-owned inventory captured player=%s source=%s target=%s phase=%s revision=%d items=%d held=%d%n",
                    target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase,
                    inventory.revision(), inventory.items().size(), inventory.selectedHotbarSlot());
            return inventory;
        } catch (Exception e) {
            System.err.printf("[gateway] Paper inventory export failed player=%s source=%s target=%s phase=%s: %s%n",
                    target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase, rootMessage(e));
            return null;
        }
    }

    private PlayerLifecycleSnapshot captureSourceLifecycleState(BackendSession target, String phase) {
        BackendSession source = sessions.get(target.playerId);
        if (source == null || source == target || source.closing.get()
                || source.client == null || !source.client.isConnected() || !source.verified.get()) {
            return null;
        }
        try {
            BackendPlayerStateResponse response = shardClient.backendPlayerState(source.route,
                    new BackendPlayerStateRequest(source.playerId, source.sessionId));
            if (!response.ok() || response.state() == null
                    || !source.playerId.equals(response.playerId())
                    || !source.sessionId.equals(response.sessionId())) {
                System.err.printf("[gateway] Paper lifecycle export rejected player=%s source=%s target=%s phase=%s message=%s%n",
                        target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase,
                        response.message());
                return null;
            }
            PlayerLifecycleSnapshot lifecycle = response.state();
            System.out.printf("[gateway] Paper-owned lifecycle captured player=%s source=%s target=%s phase=%s revision=%d effects=%d attributes=%d cooldowns=%d xp=%d/%d alive=%s%n",
                    target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase,
                    lifecycle.revision(), lifecycle.effects().size(), lifecycle.attributes().size(),
                    lifecycle.cooldowns().size(), lifecycle.experienceLevel(), lifecycle.totalExperience(),
                    lifecycle.alive());
            return lifecycle;
        } catch (Exception e) {
            System.err.printf("[gateway] Paper lifecycle export failed player=%s source=%s target=%s phase=%s: %s%n",
                    target.frontend.getUsername(), source.route.shardId(), target.route.shardId(), phase,
                    rootMessage(e));
            return null;
        }
    }

    private void awaitPendingPaperInventoryAction(BackendSession source) {
        long actionNanos = source.lastPaperInventoryActionNanos.get();
        if (actionNanos <= 0L) return;

        long waitStartedNanos = System.nanoTime();
        long deadlineNanos = waitStartedNanos
                + TimeUnit.MILLISECONDS.toNanos(PAPER_INVENTORY_ACTION_MAX_WAIT_MILLIS);
        while (!source.closing.get() && source.client != null && source.client.isConnected()) {
            long now = System.nanoTime();
            long latestActionNanos = source.lastPaperInventoryActionNanos.get();
            if (latestActionNanos > actionNanos) actionNanos = latestActionNanos;

            long responseNanos = source.lastBackendInventoryPacketNanos.get();
            boolean responseAfterAction = responseNanos >= actionNanos;
            boolean responseQuiet = responseAfterAction
                    && now - responseNanos >= TimeUnit.MILLISECONDS.toNanos(PAPER_INVENTORY_ACTION_QUIET_MILLIS);
            boolean actionSettledWithoutResponse = !responseAfterAction
                    && now - actionNanos >= TimeUnit.MILLISECONDS.toNanos(PAPER_INVENTORY_ACTION_SETTLE_MILLIS);
            if (responseQuiet || actionSettledWithoutResponse || now >= deadlineNanos) {
                source.lastPaperInventoryActionNanos.compareAndSet(actionNanos, 0L);
                long waitedMillis = TimeUnit.NANOSECONDS.toMillis(now - waitStartedNanos);
                System.out.printf("[gateway] Paper inventory action settle completed player=%s shard=%s session=%s waited=%dms responseObserved=%s%n",
                        source.frontend.getUsername(), source.route.shardId(), source.sessionId,
                        waitedMillis, responseAfterAction);
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void enforceConnectTimeout(BackendSession state) {
        if (!isTracked(state) || state.ready.get() || state.closing.get()) return;
        failConnect(state, "backend Paper player did not reach play state within "
                + Math.max(2000L, config.backendPlayerConnectTimeoutMillis) + "ms");
    }

    private void failConnect(BackendSession state, String message) {
        if (!isTracked(state) || state.closing.get()) return;
        boolean active = sessions.remove(state.playerId, state);
        boolean standby = standbySessions.remove(state.playerId, state);
        if (!active && !standby) return;
        boolean respawnTarget = state.respawnTransferTarget;
        if (respawnTarget) rollbackRespawnTarget(state, message);
        long retryDelay = Math.max(250L, config.backendPlayerReconnectDelayMillis);
        retryNotBeforeMillis.put(state.playerId, System.currentTimeMillis() + retryDelay);
        System.err.printf("[gateway] real backend Paper player unavailable player=%s shard=%s session=%s standby=%s: %s%n",
                state.frontend.getUsername(), state.route.shardId(), state.sessionId, standby, message);
        if (!config.playerStatusTitlesEnabled && (active || state.commitRequested.get())) {
            sendFrontend(state.frontend, Component.text("ServerMesh real Paper player unavailable on "
                    + state.route.shardId() + ": " + message + " (console command fallback remains active)"));
        }
        closeState(state, "backend-connect-failed", true);
        if (respawnTarget) return;
        if (state.commitRequested.get() && !closed.get() && state.frontend.isOnline()) {
            scheduler.schedule(() -> {
                retryNotBeforeMillis.remove(state.playerId);
                reconcileAsync(state.frontend, state.frontend.getPosition(), state.frontend.isOnGround(),
                        "handoff-target-retry");
            }, retryDelay, TimeUnit.MILLISECONDS);
        }
    }

    private void handleRespawnSettleTimeout(BackendSession source) {
        if (!isActiveSession(source) || !source.respawnInProgress.get()) return;
        boolean sameShardRedirect = source.pendingRespawnTarget != null
                && source.route.shardId().equals(source.pendingRespawnTargetShardId);
        if (sameShardRedirect) {
            Pos fallback = source.respawnFallbackTarget != null
                    ? source.respawnFallbackTarget : source.preRespawnPosition;
            if (fallback != null && source.respawnInProgress.compareAndSet(true, false)) {
                rollbackSameShardRespawn(source, fallback, "same-shard respawn settle timed out");
            }
            return;
        }
        BackendSession target = standbySessions.get(source.playerId);
        boolean crossShardTransfer = target != null && target.respawnTransferTarget
                && target.route.shardId().equals(source.pendingRespawnTargetShardId);
        if (crossShardTransfer && source.respawnSourceSettled.get()
                && source.respawnExtendedTimeoutScheduled.compareAndSet(false, true)) {
            long extension = Math.max(5000L, config.backendPlayerConnectTimeoutMillis + 2000L);
            scheduler.schedule(() -> handleRespawnSettleTimeout(source), extension, TimeUnit.MILLISECONDS);
            System.out.printf("[gateway] Paper cross-shard respawn waiting for prepared target player=%s source=%s target=%s extension=%dms%n",
                    source.frontend.getUsername(), source.route.shardId(), target.route.shardId(), extension);
            return;
        }
        if (!source.respawnInProgress.compareAndSet(true, false)) return;
        if (crossShardTransfer) {
            rollbackRespawnTarget(target, source.respawnSourceSettled.get()
                    ? "prepared respawn target timed out" : "source Paper respawn settle timed out");
            if (standbySessions.remove(target.playerId, target)) {
                closeState(target, source.respawnSourceSettled.get()
                        ? "respawn-target-timeout" : "respawn-source-settle-timeout", true);
            }
        }
        source.pendingRespawnTarget = null;
        source.pendingRespawnTargetShardId = "";
        source.respawnSourceSettled.set(false);
        source.respawnExtendedTimeoutScheduled.set(false);
        source.sameShardRespawnTeleportRequested.set(false);
        System.err.printf("[gateway] Paper-owned respawn settle timed out player=%s shard=%s session=%s%n",
                source.frontend.getUsername(), source.route.shardId(), source.sessionId);
    }

    private void commitRespawnTargetWhenReady(BackendSession target) {
        if (!isStandbySession(target) || target.closing.get() || !target.respawnTransferTarget
                || !target.ready.get() || !target.verified.get()
                || target.client == null || !target.client.isConnected()) {
            return;
        }
        if (!target.respawnAuthorityMoveStarted.compareAndSet(false, true)) return;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            BackendSession source = sessions.get(target.playerId);
            Pos respawnPosition = target.respawnTransferPosition;
            if (source == null || source.closing.get() || respawnPosition == null
                    || !target.frontend.isOnline()) {
                target.respawnAuthorityMoveStarted.set(false);
                failConnect(target, "cross-shard respawn source disappeared before commit");
                return;
            }
            if (!source.respawnSourceSettled.get()) {
                target.respawnAuthorityMoveStarted.set(false);
                return;
            }
            if (!authorityRouter.playerRespawned(target.frontend, respawnPosition)) {
                target.respawnAuthorityMoveStarted.set(false);
                failConnect(target, "semantic authority rejected cross-shard respawn target "
                        + target.route.shardId());
                return;
            }
            target.commitRequested.set(true);
            target.commitRequestedAtMillis = System.currentTimeMillis();
            lastObservedPositions.put(target.playerId, respawnPosition);
            commitWhenReady(target, "paper-cross-shard-respawn");
        });
    }

    private void rollbackRespawnTarget(BackendSession target, String reason) {
        if (target == null || !target.respawnTransferTarget) return;
        BackendSession source = sessions.get(target.playerId);
        if (source == null || source == target || source.closing.get()) return;
        if (!target.route.shardId().equals(source.pendingRespawnTargetShardId)) return;

        Pos fallback = source.respawnFallbackTarget;
        Pos rollbackPosition = fallback != null ? fallback : source.preRespawnPosition;
        source.pendingRespawnTarget = null;
        source.pendingRespawnTargetShardId = "";
        source.respawnFallbackTarget = null;
        source.respawnSourceSettled.set(false);
        source.respawnExtendedTimeoutScheduled.set(false);
        source.sameShardRespawnTeleportRequested.set(false);
        source.respawnInProgress.set(false);

        System.err.printf("[gateway] Paper cross-shard respawn rolled back player=%s source=%s failedTarget=%s reason=%s fallback=%s%n",
                source.frontend.getUsername(), source.route.shardId(), target.route.shardId(), reason,
                rollbackPosition == null ? "pending-source-teleport"
                        : String.format("%.2f,%.2f,%.2f", rollbackPosition.x(), rollbackPosition.y(), rollbackPosition.z()));
        if (rollbackPosition == null || !source.frontend.isOnline()) return;
        Pos applied = rollbackPosition;
        scheduleFrontendTeleport(source, applied, "paper-cross-shard-respawn-rollback", false, () -> {
            source.latestPosition = applied;
            source.latestOnGround = false;
            lastObservedPositions.put(source.playerId, applied);
            authorityRouter.playerRespawned(source.frontend, applied);
            playerMoved(source.frontend, applied, false);
        });
    }

    private void commitWhenReady(BackendSession target, String reason) {
        if (!isStandbySession(target) || target.closing.get()) return;
        target.commitRequested.set(true);
        if (!target.ready.get() || !target.verified.get() || target.client == null || !target.client.isConnected()) {
            return;
        }
        if (!target.commitStarted.compareAndSet(false, true)) return;
        lifecycleExecutor.submit(() -> commitTarget(target, reason));
    }

    private void commitTarget(BackendSession target, String reason) {
        if (!isStandbySession(target) || target.closing.get() || !target.frontend.isOnline()) {
            target.commitStarted.set(false);
            return;
        }
        String authorityShard = authorityRouter.authorityShardId(target.playerId);
        if (!target.route.shardId().equals(authorityShard)) {
            target.commitStarted.set(false);
            if (target.respawnTransferTarget) {
                rollbackRespawnTarget(target, "authority did not move to respawn target");
            }
            if (standbySessions.remove(target.playerId, target)) {
                closeState(target, "authority-no-longer-targets-standby", true);
            }
            return;
        }

        Pos position = target.respawnTransferTarget && target.respawnTransferPosition != null
                ? target.respawnTransferPosition : target.frontend.getPosition();
        boolean onGround = target.respawnTransferTarget || target.frontend.isOnGround();
        long sequence = authorityRouter.currentInputSequence(target.playerId);
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(target.frontend, position, onGround, sequence,
                target.route.shardId(), target.dimension);
        target.activationInProgress.set(true);
        if (target.admittedStandby) {
            try {
                PlayerInventorySnapshot inventory = null;
                if (config.backendPlayerInventoryTransferEnabled) {
                    inventory = captureSourceInventory(target, "handoff-activate");
                    if (inventory == null) inventory = target.preparedInventory;
                }
                PlayerLifecycleSnapshot lifecycleState = null;
                if (config.backendPlayerLifecycleTransferEnabled) {
                    lifecycleState = captureSourceLifecycleState(target, "handoff-activate");
                    if (lifecycleState == null) lifecycleState = target.preparedLifecycleState;
                }
                Ack activated = shardClient.activateBackendPlayerSession(target.route,
                        new BackendPlayerSessionActivateRequest(target.playerId, target.sessionId, snapshot, inventory,
                                lifecycleState, System.currentTimeMillis()));
                if (!activated.ok()) {
                    target.activationInProgress.set(false);
                    target.commitStarted.set(false);
                    if (target.respawnTransferTarget) {
                        rollbackRespawnTarget(target, "respawn target activation rejected: " + activated.message());
                    }
                    if (standbySessions.remove(target.playerId, target)) {
                        closeState(target, "standby-activation-rejected", true);
                    }
                    if (!target.respawnTransferTarget) {
                        scheduler.execute(() -> reconcileAsync(target.frontend, position, onGround,
                                "standby-activation-fallback"));
                    }
                    return;
                }
            } catch (Exception e) {
                target.activationInProgress.set(false);
                target.commitStarted.set(false);
                if (target.respawnTransferTarget) {
                    rollbackRespawnTarget(target, "respawn target activation failed: " + rootMessage(e));
                }
                if (standbySessions.remove(target.playerId, target)) {
                    closeState(target, "standby-activation-failed", true);
                }
                if (!target.respawnTransferTarget) {
                    scheduler.execute(() -> reconcileAsync(target.frontend, position, onGround,
                            "standby-activation-exception"));
                }
                return;
            }
        }

        if (!standbySessions.remove(target.playerId, target)) {
            target.activationInProgress.set(false);
            target.commitStarted.set(false);
            return;
        }
        BackendSession previous = sessions.get(target.playerId);
        if (previous != null && previous != target) {
            closeBackendContainer(previous, "authority-handoff", true, true);
        }
        previous = sessions.put(target.playerId, target);
        target.latestPosition = position;
        target.backendPosition = position;
        target.latestOnGround = onGround;
        target.pendingTeleportTarget = null;
        target.movementSuppressed.set(false);
        target.respawnInProgress.set(false);
        target.pendingRespawnTarget = null;
        target.pendingRespawnTargetShardId = "";
        retryNotBeforeMillis.remove(target.playerId);

        if (target.respawnTransferTarget) {
            if (previous != null && previous != target) {
                previous.respawnInProgress.set(false);
                previous.respawnSourceSettled.set(false);
                previous.respawnExtendedTimeoutScheduled.set(false);
                previous.sameShardRespawnTeleportRequested.set(false);
                previous.pendingRespawnTarget = null;
                previous.pendingRespawnTargetShardId = "";
            }
            System.out.printf("[gateway] Paper cross-shard respawn committed player=%s source=%s target=%s session=%s position=%.2f,%.2f,%.2f%n",
                    target.frontend.getUsername(), previous == null ? "none" : previous.route.shardId(),
                    target.route.shardId(), target.sessionId, position.x(), position.y(), position.z());
        }

        long now = System.currentTimeMillis();
        long preparedMillis = Math.max(0L, now - target.createdAtMillis);
        long commitWaitMillis = target.commitRequestedAtMillis == 0L
                ? 0L : Math.max(0L, now - target.commitRequestedAtMillis);
        System.out.printf("[gateway] prepared real backend handoff committed player=%s oldShard=%s newShard=%s session=%s admittedStandby=%s preparedFor=%dms commitWait=%dms reason=%s%n",
                target.frontend.getUsername(), previous == null ? "none" : previous.route.shardId(),
                target.route.shardId(), target.sessionId, target.admittedStandby,
                preparedMillis, commitWaitMillis, reason);

        if (previous != null && previous != target) {
            closeState(previous, "prepared-handoff-to-" + target.route.shardId(), true);
        }
        long settle = Math.max(0L, config.backendPlayerHandoffActivationSettleMillis);
        scheduler.schedule(() -> {
            if (!isActiveSession(target) || target.closing.get()) return;
            target.activationInProgress.set(false);
            flushPendingLifecyclePackets(target);
            flushBackendEnvironment(target);
            flushPaperRecipes(target);
            sendMovement(target);
        }, settle, TimeUnit.MILLISECONDS);
    }

    /** Sample the frontend's native input flags, including shift, before use-on.
     * Paper owns placement/use semantics; movement coordinates still use the
     * existing gateway movement path.
     */
    private void sendCurrentInput(BackendSession state) {
        var inputs = state.frontend.inputs();
        var packet = new ServerboundPlayerInputPacket(inputs.forward(), inputs.backward(), inputs.left(),
                inputs.right(), inputs.jump(), state.frontend.isSneaking(), inputs.sprint());
        synchronized (state) {
            if (packet.equals(state.lastSentInput)) return;
            state.client.send(packet);
            state.lastSentInput = packet;
        }
    }

    private void sendMovement(BackendSession state) {
        ClientSession client = state.client;
        Pos position = state.latestPosition;
        if (!isControllingSession(state) || client == null || position == null || !client.isConnected()
                || state.closing.get() || state.activationInProgress.get() || state.movementSuppressed.get()) return;
        try {
            sendCurrentInput(state);
            client.send(new ServerboundMovePlayerPosRotPacket(
                    state.latestOnGround,
                    false,
                    position.x(), position.y(), position.z(),
                    position.yaw(), position.pitch()
            ));
            state.backendPosition = position;
        } catch (RuntimeException e) {
            System.err.printf("[gateway] backend movement send failed player=%s shard=%s: %s%n",
                    state.frontend.getUsername(), state.route.shardId(), e.getMessage());
        }
    }

    private void handleBackendTeleport(BackendSession state, Session session, ClientboundPlayerPositionPacket packet) {
        Pos target = resolveBackendTeleport(state, packet);
        if (!isControllingSession(state) || state.activationInProgress.get()) {
            acknowledgeSilentBackendTeleport(state, session, packet, target);
            return;
        }
        boolean completingRespawn = state.respawnInProgress.get();
        Pos meshRespawnTarget = state.pendingRespawnTarget;
        boolean meshDirectedRespawn = completingRespawn && meshRespawnTarget != null;
        if (meshDirectedRespawn) {
            if (state.route.shardId().equals(state.pendingRespawnTargetShardId)) {
                handleSameShardRespawnTeleport(state, session, packet, target, meshRespawnTarget);
            } else {
                state.backendPosition = target;
                state.respawnFallbackTarget = target;
                acknowledgeRedirectedRespawnTeleport(state, session, packet, target, meshRespawnTarget);
            }
            return;
        }

        state.backendPosition = target;
        state.latestPosition = target;
        state.latestOnGround = false;
        state.pendingTeleportTarget = target;
        state.movementSuppressed.set(true);
        state.teleportReapplyCount = 0;
        state.teleportBarrierDeadlineMillis = System.currentTimeMillis()
                + Math.max(1000L, config.backendPlayerTeleportMovementHoldMillis);

        scheduleFrontendTeleport(state, target, completingRespawn
                        ? "paper-respawn" : state.ready.get() ? "paper-correction" : "initial-paper-spawn", true,
                () -> {
                    acknowledgeActiveBackendTeleport(state, session, packet, target);
                    if (completingRespawn && state.respawnInProgress.compareAndSet(true, false)) {
                        state.pendingRespawnTarget = null;
                        state.pendingRespawnTargetShardId = "";
                        System.out.printf("[gateway] Paper-owned respawn settled player=%s shard=%s session=%s position=%.2f,%.2f,%.2f%n",
                                state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                                target.x(), target.y(), target.z());
                    }
                });
    }

    private void acknowledgeSilentBackendTeleport(BackendSession state,
                                                   Session session,
                                                   ClientboundPlayerPositionPacket packet,
                                                   Pos target) {
        state.backendPosition = target;
        state.latestPosition = target;
        state.latestOnGround = false;
        try {
            session.send(new ServerboundAcceptTeleportationPacket(packet.getId()));
            if (state.playerLoadedSent.compareAndSet(false, true)) {
                session.send(ServerboundPlayerLoadedPacket.INSTANCE);
            }
            if (state.ready.compareAndSet(false, true)) {
                System.out.printf("[gateway] real backend Paper protocol ready player=%s shard=%s session=%s standby=%s login=%s%n",
                        state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                        isStandbySession(state), state.openResponse == null ? "" : state.openResponse.loginUsername());
                scheduler.schedule(() -> verifyRealPlayer(state, 1),
                        Math.max(0L, config.backendPlayerStatusVerifyDelayMillis), TimeUnit.MILLISECONDS);
            }
        } catch (RuntimeException e) {
            failConnect(state, "backend standby teleport acknowledgement failed: " + rootMessage(e));
        }
    }

    private void handleSameShardRespawnTeleport(BackendSession state,
                                                   Session session,
                                                   ClientboundPlayerPositionPacket packet,
                                                   Pos paperTarget,
                                                   Pos meshTarget) {
        double tolerance = Math.max(0.25D, config.backendPlayerTeleportAcceptToleranceBlocks);
        if (distanceSquared(paperTarget, meshTarget) <= tolerance * tolerance) {
            completeSameShardRespawnTeleport(state, session, packet, paperTarget, meshTarget);
            return;
        }

        state.backendPosition = paperTarget;
        state.respawnFallbackTarget = paperTarget;
        if (!state.sameShardRespawnTeleportRequested.compareAndSet(false, true)) {
            acknowledgePrivateRespawnTeleport(state, session, packet, paperTarget, null);
            return;
        }
        acknowledgePrivateRespawnTeleport(state, session, packet, paperTarget, () ->
                lifecycleExecutor.submit(() -> {
                    try {
                        Ack response = shardClient.teleportBackendPlayerSession(state.route,
                                new BackendPlayerTeleportRequest(
                                        state.playerId,
                                        state.sessionId,
                                        new PlayerPose(meshTarget.x(), meshTarget.y(), meshTarget.z(),
                                                meshTarget.yaw(), meshTarget.pitch()),
                                        "servermesh-same-shard-respawn",
                                        System.currentTimeMillis()
                                ));
                        if (!response.ok()) {
                            throw new IllegalStateException(response.message());
                        }
                        System.out.printf("[gateway] Paper same-shard respawn teleport requested player=%s shard=%s session=%s paperFallback=%.2f,%.2f,%.2f meshTarget=%.2f,%.2f,%.2f%n",
                                state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                                paperTarget.x(), paperTarget.y(), paperTarget.z(),
                                meshTarget.x(), meshTarget.y(), meshTarget.z());
                    } catch (Exception e) {
                        MinecraftServer.getSchedulerManager().scheduleNextTick(() ->
                                rollbackSameShardRespawn(state, paperTarget, rootMessage(e)));
                    }
                }));
    }

    private void acknowledgePrivateRespawnTeleport(BackendSession state,
                                                    Session session,
                                                    ClientboundPlayerPositionPacket packet,
                                                    Pos paperTarget,
                                                    Runnable afterAcknowledged) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isActiveSession(state) || state.closing.get() || !state.frontend.isOnline()) return;
            try {
                session.send(new ServerboundAcceptTeleportationPacket(packet.getId()));
                if (state.playerLoadedSent.compareAndSet(false, true)) {
                    session.send(ServerboundPlayerLoadedPacket.INSTANCE);
                }
                state.backendPosition = paperTarget;
                if (afterAcknowledged != null) afterAcknowledged.run();
            } catch (RuntimeException e) {
                rollbackSameShardRespawn(state, paperTarget,
                        "private Paper respawn acknowledgement failed: " + rootMessage(e));
            }
        });
    }

    private void completeSameShardRespawnTeleport(BackendSession state,
                                                  Session session,
                                                  ClientboundPlayerPositionPacket packet,
                                                  Pos paperTarget,
                                                  Pos meshTarget) {
        Pos finalTarget = paperTarget;
        state.backendPosition = finalTarget;
        state.latestPosition = finalTarget;
        state.latestOnGround = true;
        state.pendingTeleportTarget = finalTarget;
        state.movementSuppressed.set(true);
        state.teleportReapplyCount = 0;
        state.teleportBarrierDeadlineMillis = System.currentTimeMillis()
                + Math.max(1000L, config.backendPlayerTeleportMovementHoldMillis);
        lastObservedPositions.put(state.playerId, finalTarget);

        scheduleFrontendTeleport(state, finalTarget, "paper-same-shard-respawn", true, () ->
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (!isActiveSession(state) || state.closing.get() || !state.frontend.isOnline()) return;
                    try {
                        session.send(new ServerboundAcceptTeleportationPacket(packet.getId()));
                        if (state.playerLoadedSent.compareAndSet(false, true)) {
                            session.send(ServerboundPlayerLoadedPacket.INSTANCE);
                        }
                        state.backendPosition = finalTarget;
                        state.latestPosition = finalTarget;
                        state.latestOnGround = true;
                        state.pendingTeleportTarget = null;
                        state.movementSuppressed.set(false);
                        state.pendingRespawnTarget = null;
                        state.pendingRespawnTargetShardId = "";
                        state.respawnFallbackTarget = null;
                        state.respawnSourceSettled.set(false);
                        state.respawnExtendedTimeoutScheduled.set(false);
                        state.sameShardRespawnTeleportRequested.set(false);
                        state.respawnInProgress.set(false);
                        authorityRouter.playerRespawned(state.frontend, finalTarget);
                        playerMoved(state.frontend, finalTarget, true);
                        System.out.printf("[gateway] Paper same-shard respawn committed player=%s shard=%s session=%s position=%.2f,%.2f,%.2f expected=%.2f,%.2f,%.2f%n",
                                state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                                finalTarget.x(), finalTarget.y(), finalTarget.z(),
                                meshTarget.x(), meshTarget.y(), meshTarget.z());
                    } catch (RuntimeException e) {
                        rollbackSameShardRespawn(state, finalTarget,
                                "final Paper respawn acknowledgement failed: " + rootMessage(e));
                    }
                }));
    }

    private void rollbackSameShardRespawn(BackendSession state, Pos paperFallback, String reason) {
        if (!isActiveSession(state) || state.closing.get()) return;
        state.pendingRespawnTarget = null;
        state.pendingRespawnTargetShardId = "";
        state.respawnFallbackTarget = null;
        state.respawnSourceSettled.set(false);
        state.respawnExtendedTimeoutScheduled.set(false);
        state.sameShardRespawnTeleportRequested.set(false);
        state.respawnInProgress.set(false);
        state.pendingTeleportTarget = null;
        state.movementSuppressed.set(false);
        System.err.printf("[gateway] Paper same-shard respawn redirect rolled back player=%s shard=%s session=%s reason=%s fallback=%.2f,%.2f,%.2f%n",
                state.frontend.getUsername(), state.route.shardId(), state.sessionId, reason,
                paperFallback.x(), paperFallback.y(), paperFallback.z());
        lifecycleExecutor.submit(() -> {
            try {
                Ack response = shardClient.teleportBackendPlayerSession(state.route,
                        new BackendPlayerTeleportRequest(
                                state.playerId,
                                state.sessionId,
                                new PlayerPose(paperFallback.x(), paperFallback.y(), paperFallback.z(),
                                        paperFallback.yaw(), paperFallback.pitch()),
                                "servermesh-same-shard-respawn-rollback",
                                System.currentTimeMillis()
                        ));
                if (!response.ok()) {
                    System.err.printf("[gateway] Paper same-shard respawn backend rollback rejected player=%s shard=%s: %s%n",
                            state.frontend.getUsername(), state.route.shardId(), response.message());
                }
            } catch (Exception e) {
                System.err.printf("[gateway] Paper same-shard respawn backend rollback failed player=%s shard=%s: %s%n",
                        state.frontend.getUsername(), state.route.shardId(), rootMessage(e));
            }
        });
        scheduleFrontendTeleport(state, paperFallback, "paper-same-shard-respawn-rollback", false, () -> {
            state.latestPosition = paperFallback;
            state.backendPosition = paperFallback;
            state.latestOnGround = false;
            lastObservedPositions.put(state.playerId, paperFallback);
            authorityRouter.playerRespawned(state.frontend, paperFallback);
            playerMoved(state.frontend, paperFallback, false);
        });
    }

    private void acknowledgeRedirectedRespawnTeleport(BackendSession state,
                                                      Session session,
                                                      ClientboundPlayerPositionPacket packet,
                                                      Pos paperFallback,
                                                      Pos meshTarget) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isActiveSession(state) || state.closing.get() || !state.frontend.isOnline()) return;
            try {
                session.send(new ServerboundAcceptTeleportationPacket(packet.getId()));
                if (state.playerLoadedSent.compareAndSet(false, true)) {
                    session.send(ServerboundPlayerLoadedPacket.INSTANCE);
                }
                state.respawnSourceSettled.set(true);
                BackendSession preparedTarget = standbySessions.get(state.playerId);
                if (preparedTarget != null && preparedTarget.respawnTransferTarget
                        && preparedTarget.route.shardId().equals(state.pendingRespawnTargetShardId)) {
                    commitRespawnTargetWhenReady(preparedTarget);
                }
                System.out.printf("[gateway] Paper respawn source settled for cross-shard transfer player=%s source=%s target=%s session=%s paperFallback=%.2f,%.2f,%.2f meshTarget=%.2f,%.2f,%.2f%n",
                        state.frontend.getUsername(), state.route.shardId(), state.pendingRespawnTargetShardId,
                        state.sessionId, paperFallback.x(), paperFallback.y(), paperFallback.z(),
                        meshTarget.x(), meshTarget.y(), meshTarget.z());
            } catch (RuntimeException e) {
                System.err.printf("[gateway] redirected Paper respawn acknowledgement failed player=%s shard=%s: %s%n",
                        state.frontend.getUsername(), state.route.shardId(), rootMessage(e));
            }
        });
    }

    private void acknowledgeActiveBackendTeleport(BackendSession state,
                                                  Session session,
                                                  ClientboundPlayerPositionPacket packet,
                                                  Pos target) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isActiveSession(state) || state.closing.get() || !state.frontend.isOnline()) return;
            try {
                session.send(new ServerboundAcceptTeleportationPacket(packet.getId()));
                if (state.playerLoadedSent.compareAndSet(false, true)) {
                    session.send(ServerboundPlayerLoadedPacket.INSTANCE);
                }
                authorityRouter.playerMoved(state.frontend, target, false);
                if (state.ready.compareAndSet(false, true)) {
                    System.out.printf("[gateway] real backend Paper protocol ready player=%s shard=%s session=%s standby=false login=%s%n",
                            state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                            state.openResponse == null ? "" : state.openResponse.loginUsername());
                    scheduler.schedule(() -> verifyRealPlayer(state, 1),
                            Math.max(0L, config.backendPlayerStatusVerifyDelayMillis), TimeUnit.MILLISECONDS);
                } else {
                    System.out.printf("[gateway] Paper teleport relayed player=%s shard=%s session=%s teleportId=%d target=%.2f,%.2f,%.2f%n",
                            state.frontend.getUsername(), state.route.shardId(), state.sessionId, packet.getId(),
                            target.x(), target.y(), target.z());
                }
                playerMoved(state.frontend, target, false);
            } catch (RuntimeException e) {
                System.err.printf("[gateway] backend teleport acknowledgement failed player=%s shard=%s: %s%n",
                        state.frontend.getUsername(), state.route.shardId(), e.getMessage());
            }
        });
    }

    private void scheduleFrontendTeleport(BackendSession state,
                                          Pos target,
                                          String reason,
                                          boolean reportFailure,
                                          Runnable afterApplied) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isActiveSession(state) || state.closing.get() || !state.frontend.isOnline()) return;
            try {
                ChunkStreamDiagnostics diagnostics = chunkStreamDiagnostics;
                if (diagnostics != null) {
                    diagnostics.observe(state.frontend, playerDimensions.dimension(state.frontend), target,
                            "paper-teleport-request:" + reason);
                }
                var future = state.frontend.teleport(target);
                if (future == null) {
                    if (afterApplied != null) afterApplied.run();
                    return;
                }
                future.whenComplete((ignored, error) -> {
                    if (error != null) {
                        if (reportFailure) {
                            String failure = rootMessage(error);
                            System.err.printf("[gateway] frontend Paper-teleport relay failed player=%s shard=%s reason=%s: %s%n",
                                    state.frontend.getUsername(), state.route.shardId(), reason, failure);
                            failConnect(state, "frontend Paper-teleport relay failed: " + failure);
                        }
                        return;
                    }
                    if (afterApplied != null) afterApplied.run();
                });
            } catch (RuntimeException e) {
                if (reportFailure) {
                    String failure = rootMessage(e);
                    System.err.printf("[gateway] frontend Paper-teleport relay failed player=%s shard=%s reason=%s: %s%n",
                            state.frontend.getUsername(), state.route.shardId(), reason, failure);
                    failConnect(state, "frontend Paper-teleport relay failed: " + failure);
                }
            }
        });
    }

    private Pos resolveBackendTeleport(BackendSession state, ClientboundPlayerPositionPacket packet) {
        Pos base = state.backendPosition != null ? state.backendPosition
                : state.latestPosition != null ? state.latestPosition : state.frontend.getPosition();
        Set<PositionElement> relative = Set.copyOf(packet.getRelatives());
        double x = relative.contains(PositionElement.X) ? base.x() + packet.getPosition().getX() : packet.getPosition().getX();
        double y = relative.contains(PositionElement.Y) ? base.y() + packet.getPosition().getY() : packet.getPosition().getY();
        double z = relative.contains(PositionElement.Z) ? base.z() + packet.getPosition().getZ() : packet.getPosition().getZ();
        float yaw = relative.contains(PositionElement.Y_ROT) ? base.yaw() + packet.getYRot() : packet.getYRot();
        float pitch = relative.contains(PositionElement.X_ROT) ? base.pitch() + packet.getXRot() : packet.getXRot();
        return new Pos(x, y, z, yaw, pitch);
    }

    private void applyBackendHealth(BackendSession state, ClientboundSetHealthPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            Player player = state.frontend;
            if (!isControllingSession(state) || state.closing.get() || state.activationInProgress.get() || !player.isOnline()) return;
            double maxHealthValue = player.getAttributeValue(Attribute.MAX_HEALTH);
            float maxHealth = Double.isFinite(maxHealthValue)
                    ? (float) Math.max(1.0D, Math.min(Float.MAX_VALUE, maxHealthValue)) : 20.0F;
            float health = clamp(packet.getHealth(), 0.0F, maxHealth);
            int food = Math.max(0, Math.min(20, packet.getFood()));
            float saturation = clamp(packet.getSaturation(), 0.0F, Math.max(0, food));
            if (Math.abs(player.getHealth() - health) > 0.001F) player.setHealth(health);
            if (player.getFood() != food) player.setFood(food);
            if (Math.abs(player.getFoodSaturation() - saturation) > 0.001F) player.setFoodSaturation(saturation);
        });
    }

    private void applyBackendGameMode(BackendSession state,
                                      org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode mode) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isControllingSession(state) || state.closing.get() || state.activationInProgress.get()
                    || !state.frontend.isOnline()) return;
            GatewayPlayerSnapshots.applyGameMode(state.frontend, mode.name(),
                    mode == org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode.CREATIVE
                            || mode == org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode.SPECTATOR,
                    mode == org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode.SPECTATOR);
        });
    }

    private void applyBackendAbilities(BackendSession state, ClientboundPlayerAbilitiesPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isControllingSession(state) || state.closing.get() || state.activationInProgress.get()
                    || !state.frontend.isOnline()) return;
            GatewayPlayerSnapshots.applyBackendAbilities(state.frontend,
                    packet.isInvincible(), packet.isCanFly(), packet.isFlying(), packet.isCreative(),
                    packet.getFlySpeed(), packet.getWalkSpeed());
        });
    }

    private void applyBackendVelocity(BackendSession state, ClientboundSetEntityMotionPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!isControllingSession(state) || state.closing.get() || state.activationInProgress.get()
                    || !state.frontend.isOnline()) return;
            state.frontend.setVelocity(new Vec(
                    packet.getMotionX() * ServerFlag.SERVER_TICKS_PER_SECOND,
                    packet.getMotionY() * ServerFlag.SERVER_TICKS_PER_SECOND,
                    packet.getMotionZ() * ServerFlag.SERVER_TICKS_PER_SECOND));
        });
    }

    private void forwardKnownRecipe(BackendSession state, ClientPlaceRecipePacket packet) {
        synchronized (state.recipes) {
            if (state.recipes.knowsRecipe(packet.recipeDisplayId())) {
                sendTrackedInventoryAction(state, PaperContainerPacketBridge.toBackend(packet));
            }
        }
    }

    private boolean capturePaperRecipes(BackendSession state, Packet packet) {
        if (!config.backendPlayerInventoryAuthorityEnabled) return false;
        if (!(packet instanceof ClientboundUpdateRecipesPacket
                || packet instanceof ClientboundRecipeBookAddPacket
                || packet instanceof ClientboundRecipeBookRemovePacket
                || packet instanceof ClientboundRecipeBookSettingsPacket
                || packet instanceof ClientboundPlaceGhostRecipePacket)) return false;
        synchronized (state.recipes) {
            try {
                if (packet instanceof ClientboundPlaceGhostRecipePacket ghost) {
                    if (canRelayEnvironment(state) && state.recipes.catalogueReady()
                            && (ghost.getContainerId() == 0 && !state.backendContainerOpen.get()
                            || state.backendContainerOpen.get() && ghost.getContainerId() == state.backendContainerId)) {
                        state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(ghost));
                    }
                    return true;
                }
                ServerPacket.Play translated = switch (packet) {
                    case ClientboundUpdateRecipesPacket p -> PaperContainerPacketBridge.toFrontend(p, state.paperItemTags);
                    case ClientboundRecipeBookAddPacket p -> PaperContainerPacketBridge.toFrontend(p, state.paperItemTags);
                    case ClientboundRecipeBookRemovePacket p -> PaperContainerPacketBridge.toFrontend(p);
                    case ClientboundRecipeBookSettingsPacket p -> PaperContainerPacketBridge.toFrontend(p);
                    default -> throw new IllegalStateException("unknown recipe packet");
                };
                state.recipes.accept(translated);
                if (canRelayEnvironment(state)) {
                    // Replay a complete book after activation; incremental updates
                    // are applied to the session's cache, not a previous shard's book.
                    if (!state.recipes.published || packet instanceof ClientboundUpdateRecipesPacket) {
                        flushPaperRecipes(state);
                    } else if (packet instanceof ClientboundRecipeBookSettingsPacket
                            || state.recipes.bookReady()) {
                        state.frontend.sendPacket(translated);
                    }
                }
            } catch (RuntimeException e) {
                if (packet instanceof ClientboundUpdateRecipesPacket) state.recipes.invalidateCatalogue();
                if (packet instanceof ClientboundRecipeBookAddPacket || packet instanceof ClientboundRecipeBookRemovePacket)
                    state.recipes.invalidateBook();
                System.err.printf("[gateway] Paper recipe relay failed player=%s shard=%s packet=%s: %s%n",
                        state.frontend.getUsername(), state.route.shardId(), packet.getClass().getSimpleName(), rootMessage(e));
                if (canRelayEnvironment(state)) {
                    try { flushPaperRecipes(state); } catch (RuntimeException ignored) { state.recipes.published = false; }
                }
            }
        }
        return true;
    }

    private void flushPaperRecipes(BackendSession state) {
        if (!config.backendPlayerInventoryAuthorityEnabled) return;
        synchronized (state.recipes) {
            if (!canRelayEnvironment(state)) return;
            state.recipes.published = false;
            try {
                for (ServerPacket.Play packet : state.recipes.snapshot()) state.frontend.sendPacket(packet);
                state.recipes.published = true;
            } catch (RuntimeException e) {
                System.err.printf("[gateway] Paper recipe snapshot relay failed player=%s shard=%s: %s%n",
                        state.frontend.getUsername(), state.route.shardId(), rootMessage(e));
            }
        }
    }

    static boolean isNativeAnimatedBlock(int blockId) {
        return blockId == Block.NOTE_BLOCK.id() || blockId == Block.BELL.id() || blockId == Block.PISTON.id()
                || blockId == Block.STICKY_PISTON.id();
    }

    /** Relay only position-scoped utility effects from this player's controlling Paper connection. */
    private boolean relayLocalBlockEffects(BackendSession state, Packet packet) {
        try {
            if (packet instanceof ClientboundBlockEventPacket event && isNativeAnimatedBlock(event.getBlockId())) {
                var pos = event.getPosition();
                if (canRelayEnvironment(state) && state.route.bounds().containsBlock(pos.getX(), pos.getZ()))
                    state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(event));
                return true;
            }
            if (packet instanceof ClientboundSoundPacket sound && (sound.getSound().getName().contains("block.note_block.")
                    || sound.getSound().getName().contains("block.piston.")
                    || sound.getSound().getName().contains("block.bell."))) {
                if (canRelayEnvironment(state) && state.route.bounds().containsBlock(sound.getX(), sound.getZ())) {
                    SoundEvent event = SoundEvent.fromKey(sound.getSound().getName());
                    if (event != null) {
                        state.frontend.sendPacket(new SoundEffectPacket(event, Sound.Source.valueOf(sound.getCategory().name()),
                                (int) Math.floor(sound.getX()), (int) Math.floor(sound.getY()), (int) Math.floor(sound.getZ()),
                                sound.getVolume(), sound.getPitch(), sound.getSeed()));
                    }
                }
                return true;
            }
            if (packet instanceof ClientboundLevelEventPacket event
                    && (event.getEvent() == LevelEventType.SOUND_PLAY_JUKEBOX_SONG
                        || event.getEvent() == LevelEventType.SOUND_STOP_JUKEBOX_SONG)) {
                var pos = event.getPosition();
                if (!canRelayEnvironment(state) || !state.route.bounds().containsBlock(pos.getX(), pos.getZ())) return true;
                WorldEventPacket translated = PaperContainerPacketBridge.toFrontend(event);
                if (event.getEvent() == LevelEventType.SOUND_PLAY_JUKEBOX_SONG) {
                    int song = translated.data();
                    int mapped = JukeboxRegistryMapping.translate(state.jukeboxSongs, song, key -> {
                        var registry = MinecraftServer.getJukeboxSongRegistry();
                        var registryKey = registry.getKey(key);
                        return registryKey == null ? -1 : registry.getId(registryKey);
                    });
                    if (mapped < 0) {
                        if (state.missingJukeboxRegistryLogged.compareAndSet(false, true))
                            System.err.printf("[gateway] unmapped Paper jukebox song shard=%s id=%d registrySize=%d%n",
                                    state.route.shardId(), song, state.jukeboxSongs.size());
                        return true;
                    }
                    translated = new WorldEventPacket(translated.effectId(), translated.position(), mapped, translated.disableRelativeVolume());
                }
                state.frontend.sendPacket(translated);
                return true;
            }
        } catch (RuntimeException e) {
            System.err.printf("[gateway] local block effect relay failed player=%s shard=%s: %s%n",
                    state.frontend.getUsername(), state.route.shardId(), rootMessage(e));
            return true;
        }
        return false;
    }

    /** Read actual block-entity properties, never invent a disabled slot on the client. */
    private void scheduleCrafterReadback(BackendSession state, String reason) {
        BlockVec pos = state.nativeCrafterBlock;
        if (pos == null) return;
        long generation = state.backendContainerGeneration.get();
        long request = state.crafterReadbackEpoch.incrementAndGet();
        int window = state.backendContainerId;
        scheduler.schedule(() -> {
            if (!currentCrafterReadback(state, generation, request, window)) return;
            lifecycleExecutor.submit(() -> {
                if (!currentCrafterReadback(state, generation, request, window)) return;
                long properties = state.crafterPropertyEpoch.get();
                try {
                    var reply = shardClient.blockEntity(state.route, new BlockEntityRequest(state.playerId,
                            request, state.dimension, pos.blockX(), pos.blockY(), pos.blockZ()));
                    if (!reply.ok() || reply.snapshot() == null || !reply.snapshot().guiState().isCrafter()) return;
                    synchronized (state.crafterPropertyEpoch) {
                        if (!currentCrafterReadback(state, generation, request, window)
                                || properties != state.crafterPropertyEpoch.get()) return;
                        var gui = reply.snapshot().guiState();
                        for (short slot = 0; slot < 9; slot++) {
                            state.frontend.sendPacket(new WindowPropertyPacket(window, slot,
                                    (short) (gui.isCrafterSlotDisabled(slot) ? 1 : 0)));
                        }
                        state.frontend.sendPacket(new WindowPropertyPacket(window, (short) 9,
                                (short) (gui.crafterTriggered() ? 1 : 0)));
                        System.out.printf("[gateway] native crafter readback player=%s window=%d mask=%d reason=%s%n",
                                state.frontend.getUsername(), window, gui.crafterDisabledSlotsMask(), reason);
                    }
                } catch (Exception e) {
                    System.err.printf("[gateway] native crafter readback failed player=%s: %s%n",
                            state.frontend.getUsername(), rootMessage(e));
                }
            });
        }, 150L, TimeUnit.MILLISECONDS);
    }

    private boolean currentCrafterReadback(BackendSession state, long generation, long request, int window) {
        return canRelayEnvironment(state) && state.backendContainerOpen.get()
                && state.backendContainerType == ContainerType.CRAFTER_3x3.ordinal()
                && state.backendContainerGeneration.get() == generation
                && state.crafterReadbackEpoch.get() == request && state.backendContainerId == window;
    }

    private boolean canRelayEnvironment(BackendSession state) {
        return isControllingSession(state) && state.ready.get() && state.verified.get()
                && !state.closing.get() && !state.activationInProgress.get()
                && !healthMonitor.isUnavailable(state.route.shardId())
                && state.frontend.isOnline()
                && state.dimension.equals(playerDimensions.dimension(state.frontend));
    }

    private boolean captureBackendEnvironment(BackendSession state, Packet packet) {
        if (!config.backendPlayerEnvironmentRelayEnabled) return false;
        synchronized (state.environment) {
            ServerPacket.Play translated = state.environment.accept(packet);
            if (translated == null) return false;
            if (!config.worldEnvironmentSyncEnabled && canRelayEnvironment(state)) state.frontend.sendPacket(translated);
            return true;
        }
    }

    private void flushBackendEnvironment(BackendSession state) {
        if (config.worldEnvironmentSyncEnabled || !config.backendPlayerEnvironmentRelayEnabled) return;
        synchronized (state.environment) {
            if (!canRelayEnvironment(state)) return;
            for (ServerPacket.Play packet : state.environment.snapshot()) {
                state.frontend.sendPacket(packet);
            }
        }
    }

    private boolean relayOrQueueBackendCoreStatePacket(BackendSession state, Packet packet, boolean controlling) {
        boolean relayNow = controlling && !state.activationInProgress.get();
        if (packet instanceof ClientboundSetHealthPacket healthPacket) {
            if (relayNow) applyBackendHealth(state, healthPacket);
            else state.pendingHealthPacket = healthPacket;
            return true;
        }
        if (packet instanceof ClientboundGameEventPacket gameEventPacket
                && gameEventPacket.getNotification() == GameEvent.CHANGE_GAME_MODE
                && gameEventPacket.getValue() instanceof org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode mode) {
            if (relayNow) applyBackendGameMode(state, mode);
            else state.pendingGameMode = mode;
            return true;
        }
        if (packet instanceof ClientboundPlayerAbilitiesPacket abilitiesPacket) {
            if (relayNow) applyBackendAbilities(state, abilitiesPacket);
            else state.pendingAbilitiesPacket = abilitiesPacket;
            return true;
        }
        if (packet instanceof ClientboundSetEntityMotionPacket motionPacket
                && motionPacket.getEntityId() == state.backendEntityId) {
            if (relayNow) applyBackendVelocity(state, motionPacket);
            else state.pendingMotionPacket = motionPacket;
            return true;
        }
        return false;
    }

    private boolean relayOrQueueBackendLifecyclePacket(BackendSession state, Packet packet, boolean controlling) {
        if (!config.backendPlayerLifecycleAuthorityEnabled) return false;
        ServerPacket.Play frontendPacket;
        try {
            frontendPacket = convertBackendLifecyclePacket(state, packet);
        } catch (RuntimeException e) {
            System.err.printf("[gateway] Paper lifecycle packet relay failed player=%s shard=%s packet=%s: %s%n",
                    state.frontend.getUsername(), state.route.shardId(), packet.getClass().getSimpleName(),
                    rootMessage(e));
            return isBackendLifecyclePacket(packet);
        }
        if (frontendPacket == null) return false;
        if (controlling && !state.activationInProgress.get()) {
            syncFrontendAttributeShadow(state, frontendPacket);
            state.frontend.sendPacket(frontendPacket);
        } else {
            state.pendingLifecyclePackets.add(frontendPacket);
            while (state.pendingLifecyclePackets.size() > 512) {
                state.pendingLifecyclePackets.poll();
            }
        }
        return true;
    }

    private ServerPacket.Play convertBackendLifecyclePacket(BackendSession state, Packet packet) {
        if (packet instanceof ClientboundSetExperiencePacket experiencePacket) {
            return PaperPlayerStatePacketBridge.toFrontend(experiencePacket);
        }
        if (packet instanceof ClientboundUpdateMobEffectPacket effectPacket
                && effectPacket.getEntityId() == state.backendEntityId) {
            return PaperPlayerStatePacketBridge.toFrontend(effectPacket, state.frontend.getEntityId());
        }
        if (packet instanceof ClientboundRemoveMobEffectPacket effectPacket
                && effectPacket.getEntityId() == state.backendEntityId) {
            return PaperPlayerStatePacketBridge.toFrontend(effectPacket, state.frontend.getEntityId());
        }
        if (packet instanceof ClientboundSetEntityDataPacket metadataPacket
                && metadataPacket.getEntityId() == state.backendEntityId) {
            return PaperPlayerStatePacketBridge.toFrontend(metadataPacket, state.frontend.getEntityId());
        }
        if (packet instanceof ClientboundUpdateAttributesPacket attributesPacket
                && attributesPacket.getEntityId() == state.backendEntityId) {
            return PaperPlayerStatePacketBridge.toFrontend(attributesPacket, state.frontend.getEntityId());
        }
        if (packet instanceof ClientboundCooldownPacket cooldownPacket) {
            return PaperPlayerStatePacketBridge.toFrontend(cooldownPacket);
        }
        if (packet instanceof ClientboundAwardStatsPacket statisticsPacket) {
            return PaperPlayerStatePacketBridge.toFrontend(statisticsPacket);
        }
        return null;
    }

    private static boolean isBackendLifecyclePacket(Packet packet) {
        return packet instanceof ClientboundSetExperiencePacket
                || packet instanceof ClientboundUpdateMobEffectPacket
                || packet instanceof ClientboundRemoveMobEffectPacket
                || packet instanceof ClientboundSetEntityDataPacket
                || packet instanceof ClientboundUpdateAttributesPacket
                || packet instanceof ClientboundCooldownPacket
                || packet instanceof ClientboundAwardStatsPacket;
    }

    private void flushPendingLifecyclePackets(BackendSession state) {
        if (!config.backendPlayerLifecycleAuthorityEnabled || !isControllingSession(state)
                || state.closing.get() || !state.frontend.isOnline()) {
            state.pendingLifecyclePackets.clear();
            return;
        }
        List<ServerPacket.Play> lifecyclePackets = new ArrayList<>();
        ServerPacket.Play queuedPacket;
        while ((queuedPacket = state.pendingLifecyclePackets.poll()) != null) {
            lifecyclePackets.add(queuedPacket);
            syncFrontendAttributeShadow(state, queuedPacket);
        }

        ClientboundSetHealthPacket healthPacket = state.pendingHealthPacket;
        state.pendingHealthPacket = null;
        if (healthPacket != null) applyBackendHealth(state, healthPacket);
        org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode gameMode = state.pendingGameMode;
        state.pendingGameMode = null;
        if (gameMode != null) applyBackendGameMode(state, gameMode);
        ClientboundPlayerAbilitiesPacket abilitiesPacket = state.pendingAbilitiesPacket;
        state.pendingAbilitiesPacket = null;
        if (abilitiesPacket != null) applyBackendAbilities(state, abilitiesPacket);
        ClientboundSetEntityMotionPacket motionPacket = state.pendingMotionPacket;
        state.pendingMotionPacket = null;
        if (motionPacket != null) applyBackendVelocity(state, motionPacket);

        int relayed = 0;
        for (ServerPacket.Play packet : lifecyclePackets) {
            state.frontend.sendPacket(packet);
            relayed++;
        }
        if (relayed > 0) {
            System.out.printf("[gateway] Paper-owned lifecycle packets activated player=%s shard=%s session=%s packets=%d%n",
                    state.frontend.getUsername(), state.route.shardId(), state.sessionId, relayed);
        }
    }

    private static void syncFrontendAttributeShadow(BackendSession state, ServerPacket.Play packet) {
        if (!(packet instanceof EntityAttributesPacket attributesPacket)) return;
        for (EntityAttributesPacket.Property property : attributesPacket.properties()) {
            if (!Attribute.MAX_HEALTH.equals(property.attribute())) continue;
            var attribute = state.frontend.getAttribute(property.attribute());
            attribute.setBaseValue(property.value());
            attribute.clearModifiers();
            for (var modifier : property.modifiers()) attribute.addModifier(modifier);
        }
    }

    private void openBackendContainer(BackendSession state, ClientboundOpenScreenPacket packet) {
        if (!config.backendPlayerContainerRelayEnabled || !isControllingSession(state)) return;
        if (state.backendContainerOpen.get()) {
            // Paper has already replaced its previous menu. The new open-screen packet
            // replaces the public client window too, so only clear our old ownership.
            clearBackendContainer(state, "Paper-replaced-window");
        }
        state.backendContainerGeneration.incrementAndGet();
        state.backendContainerId = packet.getContainerId();
        state.backendContainerType = packet.getType().ordinal();
        state.backendContainerStateId = 0;
        state.backendContainerPlayerInventoryOffset = -1;
        state.backendContainerOpen.set(true);
        state.nativeCrafterBlock = packet.getType() == ContainerType.CRAFTER_3x3
                && System.nanoTime() - state.lastNativeMenuUseNanos < TimeUnit.SECONDS.toNanos(2)
                ? state.lastNativeMenuBlock : null;
        state.lastNativeMenuBlock = null;
        try {
            if (state.frontend.getOpenInventory() != null) {
                state.frontend.closeInventory();
            }
            state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(packet));
            System.out.printf("[gateway] Paper-owned container opened player=%s shard=%s session=%s window=%d type=%s%n",
                    state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                    state.backendContainerId, packet.getType());
            if (state.nativeCrafterBlock != null) scheduleCrafterReadback(state, "open");
        } catch (RuntimeException e) {
            System.err.printf("[gateway] Paper container open relay failed player=%s shard=%s: %s%n",
                    state.frontend.getUsername(), state.route.shardId(), rootMessage(e));
            closeBackendContainer(state, "open-relay-failed", true, true);
        }
    }

    private void relayBackendInventoryPacket(BackendSession state, Packet packet) {
        boolean inventoryAuthority = config.backendPlayerInventoryAuthorityEnabled;
        boolean ownsContainer = config.backendPlayerContainerRelayEnabled && state.backendContainerOpen.get();
        if (!inventoryAuthority && !ownsContainer) return;
        try {
            if (packet instanceof ClientboundContainerSetContentPacket contentPacket) {
                int containerId = contentPacket.getContainerId();
                if (containerId == 0 && inventoryAuthority) {
                    WindowItemsPacket frontendPacket = PaperContainerPacketBridge.toFrontend(contentPacket);
                    if (creativePersonalInventory(state)) {
                        // Creative's cursor is client-owned. A full window-0 packet
                        // includes Paper's (normally empty) cursor and would delete
                        // an item the client just lifted out of its inventory.
                        for (SetSlotPacket slot : CreativePersonalInventory.slotCorrections(frontendPacket)) {
                            state.frontend.sendPacket(slot);
                        }
                    } else {
                        state.frontend.sendPacket(frontendPacket);
                    }
                    applyPlayerInventoryContent(state, frontendPacket);
                    return;
                }
                if (!ownsContainer || containerId != state.backendContainerId) return;
                WindowItemsPacket frontendPacket = PaperContainerPacketBridge.toFrontend(contentPacket);
                state.frontend.sendPacket(frontendPacket);
                state.backendContainerStateId = contentPacket.getStateId();
                state.backendContainerPlayerInventoryOffset = NativeMenuLayout.playerInventoryOffset(
                        state.backendContainerType, frontendPacket.items().size());
                applyContainerPlayerInventoryContent(state, frontendPacket);
                return;
            }
            if (packet instanceof ClientboundContainerSetSlotPacket slotPacket) {
                int containerId = slotPacket.getContainerId();
                if (containerId == 0 && inventoryAuthority) {
                    SetSlotPacket frontendPacket = PaperContainerPacketBridge.toFrontend(slotPacket);
                    state.frontend.sendPacket(frontendPacket);
                    applyWindowZeroSlot(state, frontendPacket);
                    return;
                }
                if (containerId < 0 && inventoryAuthority) {
                    // Preserve Paper's special negative-window correction semantics on
                    // the public connection. Dedicated player-slot/cursor packets below
                    // maintain the gateway shadow inventory without guessing this mapping.
                    if (containerId != -1 || !creativePersonalInventory(state)) {
                        state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(slotPacket));
                    }
                    return;
                }
                if (!ownsContainer || containerId != state.backendContainerId) return;
                SetSlotPacket frontendPacket = PaperContainerPacketBridge.toFrontend(slotPacket);
                state.frontend.sendPacket(frontendPacket);
                state.backendContainerStateId = slotPacket.getStateId();
                applyContainerPlayerInventorySlot(state, frontendPacket);
                return;
            }
            if (packet instanceof ClientboundSetCursorItemPacket cursorPacket) {
                if (!inventoryAuthority && !ownsContainer) return;
                SetCursorItemPacket frontendPacket = PaperContainerPacketBridge.toFrontend(cursorPacket);
                if (!creativePersonalInventory(state)) state.frontend.sendPacket(frontendPacket);
                applyPlayerInventoryCursor(state, frontendPacket);
                return;
            }
            if (packet instanceof ClientboundSetPlayerInventoryPacket inventoryPacket) {
                if (!inventoryAuthority) return;
                SetPlayerInventorySlotPacket frontendPacket = PaperContainerPacketBridge.toFrontend(inventoryPacket);
                state.frontend.sendPacket(frontendPacket);
                applyPlayerInventorySlot(state, frontendPacket);
                return;
            }
            if (packet instanceof ClientboundSetHeldSlotPacket heldSlotPacket) {
                if (!inventoryAuthority) return;
                HeldItemChangePacket frontendPacket = PaperContainerPacketBridge.toFrontend(heldSlotPacket);
                state.frontend.sendPacket(frontendPacket);
                applyPlayerHeldSlot(state, frontendPacket);
                return;
            }
            if (packet instanceof ClientboundContainerSetDataPacket dataPacket) {
                if (!ownsContainer || dataPacket.getContainerId() != state.backendContainerId) return;
                synchronized (state.crafterPropertyEpoch) {
                    if (state.backendContainerType == ContainerType.CRAFTER_3x3.ordinal()) {
                        state.crafterPropertyEpoch.incrementAndGet();
                    }
                    state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(dataPacket));
                }
                return;
            }
            if (packet instanceof ClientboundContainerClosePacket closePacket) {
                if (!ownsContainer || closePacket.getContainerId() != state.backendContainerId) return;
                state.frontend.sendPacket(PaperContainerPacketBridge.toFrontend(closePacket));
                clearBackendContainer(state, "Paper-close");
            }
        } catch (RuntimeException e) {
            System.err.printf("[gateway] Paper inventory response relay failed player=%s shard=%s session=%s window=%d packet=%s: %s%n",
                    state.frontend.getUsername(), state.route.shardId(), state.sessionId, state.backendContainerId,
                    packet.getClass().getSimpleName(), rootMessage(e));
            if (ownsContainer) closeBackendContainer(state, "response-relay-failed", true, true);
        }
    }

    private boolean creativePersonalInventory(BackendSession state) {
        return CreativePersonalInventory.clientOwnsCursor(state.frontend.getGameMode(),
                state.backendContainerOpen.get(), state.frontend.getOpenInventory() != null);
    }

    private void applyPlayerInventoryContent(BackendSession state, WindowItemsPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            int count = Math.min(packet.items().size(), 46);
            for (int windowSlot = 0; windowSlot < count; windowSlot++) {
                int minestomSlot = PlayerInventoryUtils.convertWindow0SlotToMinestomSlot(windowSlot);
                if (minestomSlot >= 0 && minestomSlot < 46) {
                    state.frontend.getInventory().setItemStack(minestomSlot, packet.items().get(windowSlot), false);
                }
            }
            state.frontend.getInventory().setCursorItem(packet.carriedItem(), false);
            long revision = state.backendInventoryRevision.incrementAndGet();
            if (state.backendInventoryInitialized.compareAndSet(false, true)) {
                System.out.printf("[gateway] Paper-owned player inventory initialized player=%s shard=%s session=%s slots=%d revision=%d%n",
                        state.frontend.getUsername(), state.route.shardId(), state.sessionId, count, revision);
            }
        });
    }

    private void applyPlayerInventorySlot(BackendSession state, SetPlayerInventorySlotPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            int minestomSlot = PlayerInventoryUtils.convertPlayerInventorySlotToMinestomSlot(packet.slot());
            if (minestomSlot >= 0 && minestomSlot < 46) {
                state.frontend.getInventory().setItemStack(minestomSlot, packet.itemStack(), false);
                state.backendInventoryRevision.incrementAndGet();
            }
        });
    }

    private void applyWindowZeroSlot(BackendSession state, SetSlotPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            int windowSlot = packet.slot();
            if (windowSlot < 0 || windowSlot >= 46) return;
            int minestomSlot = PlayerInventoryUtils.convertWindow0SlotToMinestomSlot(windowSlot);
            if (minestomSlot >= 0 && minestomSlot < 46) {
                state.frontend.getInventory().setItemStack(minestomSlot, packet.itemStack(), false);
                state.backendInventoryRevision.incrementAndGet();
            }
        });
    }

    private void applyContainerPlayerInventoryContent(BackendSession state, WindowItemsPacket packet) {
        int offset = state.backendContainerPlayerInventoryOffset;
        if (offset < 0 || packet.items().size() < offset + 36) return;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            for (int relative = 0; relative < 36; relative++) {
                int playerSlot = relative < 27 ? relative + 9 : relative - 27;
                int minestomSlot = PlayerInventoryUtils.convertPlayerInventorySlotToMinestomSlot(playerSlot);
                state.frontend.getInventory().setItemStack(minestomSlot, packet.items().get(offset + relative), false);
            }
            state.frontend.getInventory().setCursorItem(packet.carriedItem(), false);
            state.backendInventoryRevision.incrementAndGet();
        });
    }

    private void applyContainerPlayerInventorySlot(BackendSession state, SetSlotPacket packet) {
        int offset = state.backendContainerPlayerInventoryOffset;
        int relative = packet.slot() - offset;
        if (offset < 0 || relative < 0 || relative >= 36) return;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            int playerSlot = relative < 27 ? relative + 9 : relative - 27;
            int minestomSlot = PlayerInventoryUtils.convertPlayerInventorySlotToMinestomSlot(playerSlot);
            state.frontend.getInventory().setItemStack(minestomSlot, packet.itemStack(), false);
            state.backendInventoryRevision.incrementAndGet();
        });
    }

    private void applyPlayerInventoryCursor(BackendSession state, SetCursorItemPacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            state.frontend.getInventory().setCursorItem(packet.itemStack(), false);
            state.backendInventoryRevision.incrementAndGet();
        });
    }

    private void applyPlayerHeldSlot(BackendSession state, HeldItemChangePacket packet) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!canApplyInventoryShadow(state)) return;
            int slot = Byte.toUnsignedInt(packet.slot());
            if (slot <= 8) state.frontend.refreshHeldSlot((byte) slot);
        });
    }

    private boolean canApplyInventoryShadow(BackendSession state) {
        return config.backendPlayerInventoryAuthorityEnabled
                && isControllingSession(state)
                && !state.closing.get()
                && state.frontend.isOnline();
    }

    private static boolean isBackendInventoryPacket(Packet packet) {
        return packet instanceof ClientboundContainerSetContentPacket
                || packet instanceof ClientboundContainerSetSlotPacket
                || packet instanceof ClientboundSetCursorItemPacket
                || packet instanceof ClientboundSetPlayerInventoryPacket
                || packet instanceof ClientboundSetHeldSlotPacket
                || packet instanceof ClientboundContainerSetDataPacket
                || packet instanceof ClientboundContainerClosePacket;
    }

    private void scheduleFrontendContainerCloseSettle(BackendSession state) {
        long generation = state.backendContainerGeneration.get();
        long settleMillis = Math.max(0L, config.backendPlayerContainerCloseSettleMillis);
        Runnable clear = () -> {
            if (state.backendContainerGeneration.get() == generation) {
                clearBackendContainer(state, "frontend-close-settled");
            }
        };
        if (settleMillis == 0L) {
            clear.run();
        } else {
            scheduler.schedule(clear, settleMillis, TimeUnit.MILLISECONDS);
        }
    }

    private void closeBackendContainer(BackendSession state,
                                       String reason,
                                       boolean notifyFrontend,
                                       boolean notifyPaper) {
        if (state == null || !state.backendContainerOpen.compareAndSet(true, false)) return;
        state.backendContainerGeneration.incrementAndGet();
        int containerId = state.backendContainerId;
        state.backendContainerId = Integer.MIN_VALUE;
        state.backendContainerType = -1;
        state.backendContainerStateId = 0;
        state.backendContainerPlayerInventoryOffset = -1;
        if (notifyFrontend && state.frontend.isOnline()) {
            try {
                state.frontend.sendPacket(new CloseWindowPacket(containerId));
            } catch (RuntimeException ignored) {
            }
        }
        if (notifyPaper && state.client != null && state.client.isConnected()) {
            try {
                state.client.send(new ServerboundContainerClosePacket(containerId));
            } catch (RuntimeException ignored) {
            }
        }
        System.out.printf("[gateway] Paper-owned container closed player=%s shard=%s session=%s window=%d reason=%s%n",
                state.frontend.getUsername(), state.route.shardId(), state.sessionId, containerId, reason);
    }

    private void clearBackendContainer(BackendSession state, String reason) {
        if (state == null || !state.backendContainerOpen.compareAndSet(true, false)) return;
        state.backendContainerGeneration.incrementAndGet();
        int containerId = state.backendContainerId;
        state.backendContainerId = Integer.MIN_VALUE;
        state.backendContainerType = -1;
        state.backendContainerStateId = 0;
        state.backendContainerPlayerInventoryOffset = -1;
        System.out.printf("[gateway] Paper-owned container ownership cleared player=%s shard=%s session=%s window=%d reason=%s%n",
                state.frontend.getUsername(), state.route.shardId(), state.sessionId, containerId, reason);
    }

    private void verifyRealPlayer(BackendSession state, int attempt) {
        if (!isTracked(state) || !state.ready.get() || state.closing.get()) return;
        lifecycleExecutor.submit(() -> {
            try {
                BackendPlayerSessionStatusResponse response = shardClient.backendPlayerSessionStatus(
                        state.route,
                        new BackendPlayerSessionStatusRequest(state.playerId, state.sessionId)
                );
                boolean identityMatches = state.playerId.equals(response.playerId())
                        && state.sessionId.equals(response.sessionId())
                        && state.route.shardId().equals(response.shardId());
                if (response.ok() && response.connected() && response.realBukkitPlayer() && identityMatches) {
                    retryNotBeforeMillis.remove(state.playerId);
                    if (state.verified.compareAndSet(false, true)) {
                        if (isStandbySession(state)) {
                            System.out.printf("[gateway] prepared real backend Paper player verified player=%s uuid=%s shard=%s session=%s admittedStandby=%s class=%s world=%s pos=%.2f,%.2f,%.2f%n",
                                    response.username(), response.playerId(), response.shardId(), response.sessionId(),
                                    state.admittedStandby, response.bukkitClass(), response.world(),
                                    response.x(), response.y(), response.z());
                        } else {
                            System.out.printf("[gateway] real backend Paper player verified player=%s uuid=%s shard=%s session=%s class=%s world=%s pos=%.2f,%.2f,%.2f%n",
                                    response.username(), response.playerId(), response.shardId(), response.sessionId(),
                                    response.bukkitClass(), response.world(), response.x(), response.y(), response.z());
                            if (!config.playerStatusTitlesEnabled) sendFrontend(state.frontend, Component.text("ServerMesh real Paper player ready on "
                                    + response.shardId() + " (" + simpleClassName(response.bukkitClass()) + ")"));
                        }
                    }
                    flushBackendEnvironment(state);
                    flushPaperRecipes(state);
                    if (state.respawnTransferTarget) {
                        commitRespawnTargetWhenReady(state);
                    } else if (state.commitRequested.get()) {
                        commitWhenReady(state, "target-verified");
                    }
                    return;
                }
                retryVerify(state, attempt, response.message());
            } catch (Exception e) {
                retryVerify(state, attempt, rootMessage(e));
            }
        });
    }

    private void retryVerify(BackendSession state, int attempt, String reason) {
        if (!isTracked(state) || state.closing.get()) return;
        if (attempt >= 10) {
            failConnect(state, "Paper did not verify the real Bukkit Player after login: " + reason);
            return;
        }
        scheduler.schedule(() -> verifyRealPlayer(state, attempt + 1), 300L, TimeUnit.MILLISECONDS);
    }

    private void onDisconnected(BackendSession state, DisconnectedEvent event) {
        boolean active = sessions.remove(state.playerId, state);
        boolean standby = standbySessions.remove(state.playerId, state);
        closeBackendContainer(state, "backend-disconnected", active, false);
        String reason = event.getReason() == null ? "unknown" : event.getReason().toString();
        System.out.printf("[gateway] real backend Paper player disconnected player=%s shard=%s session=%s active=%s standby=%s closing=%s reason=%s%n",
                state.frontend.getUsername(), state.route.shardId(), state.sessionId,
                active, standby, state.closing.get(), reason);
        if ((!active && !standby) || state.closing.get() || closed.get() || !state.frontend.isOnline()) return;
        if (state.respawnTransferTarget) {
            rollbackRespawnTarget(state, "prepared respawn target disconnected: " + reason);
            return;
        }
        long retryDelay = Math.max(250L, config.backendPlayerReconnectDelayMillis);
        retryNotBeforeMillis.put(state.playerId, System.currentTimeMillis() + retryDelay);
        if (active || state.commitRequested.get()) {
            scheduler.schedule(() -> {
                retryNotBeforeMillis.remove(state.playerId);
                reconcileAsync(state.frontend, state.frontend.getPosition(), state.frontend.isOnGround(),
                        "unexpected-backend-disconnect");
            }, retryDelay, TimeUnit.MILLISECONDS);
        }
    }

    private void closePlayerSessions(UUID playerId, String reason, boolean notifyPaper) {
        BackendSession active = sessions.remove(playerId);
        BackendSession standby = standbySessions.remove(playerId);
        if (active != null) closeState(active, reason, notifyPaper);
        if (standby != null && standby != active) closeState(standby, reason, notifyPaper);
    }

    private void closeState(BackendSession state, String reason, boolean notifyPaper) {
        if (state == null || !state.closing.compareAndSet(false, true)) return;
        for (var entry : state.pendingNativeUses.entrySet()) {
            if (state.pendingNativeUses.remove(entry.getKey(), entry.getValue())) entry.getValue().completion().accept(false);
        }
        // closePlayerSessions removes the active map entry before reaching this method.
        // An open Paper menu still proves that this session owns the public window,
        // unless handoff commit already cleared it explicitly.
        boolean ownsFrontendSlot = sessions.get(state.playerId) == state || state.backendContainerOpen.get();
        closeBackendContainer(state, reason, ownsFrontendSlot, notifyPaper);
        ClientSession client = state.client;
        if (client != null && client.isConnected()) {
            try {
                client.disconnect(Component.text("ServerMesh: " + reason));
            } catch (RuntimeException ignored) {
            }
        }
        if (notifyPaper) {
            lifecycleExecutor.submit(() -> {
                try {
                    shardClient.closeBackendPlayerSession(state.route,
                            new BackendPlayerSessionCloseRequest(state.playerId, state.sessionId, reason));
                } catch (Exception e) {
                    System.err.printf("[gateway] backend Paper close request failed player=%s shard=%s session=%s: %s%n",
                            state.frontend.getUsername(), state.route.shardId(), state.sessionId, rootMessage(e));
                }
            });
        }
    }

    private boolean isActiveSession(BackendSession state) {
        return state != null && sessions.get(state.playerId) == state;
    }

    private boolean isStandbySession(BackendSession state) {
        return state != null && standbySessions.get(state.playerId) == state;
    }

    /**
     * A session can remain connected briefly after semantic authority has moved so
     * the prepared target can commit without a login-sized gap. During that overlap,
     * only the session whose shard still matches AuthorityRouter may control the
     * public player or relay plugin output/state.
     */
    private boolean isControllingSession(BackendSession state) {
        if (!isActiveSession(state)) return false;
        String authorityShard = authorityRouter.authorityShardId(state.playerId);
        return state.route.shardId().equals(authorityShard);
    }

    private boolean isTracked(BackendSession state) {
        return isActiveSession(state) || isStandbySession(state);
    }

    private boolean supportsBackendSession(String shardId) {
        if (shardId == null || shardId.isBlank()) return false;
        if (config.backendPlayerSessionShardIds == null || config.backendPlayerSessionShardIds.isEmpty()) return true;
        return config.backendPlayerSessionShardIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .anyMatch(shardId::equals);
    }

    private boolean enabled() {
        return config.backendPlayerSessionsEnabled && !closed.get();
    }

    private void sendFrontend(Player player, Component component) {
        sendFrontend(player, component, false);
    }

    private void sendFrontend(Player player, Component component, boolean overlay) {
        if (player == null || component == null) return;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!player.isOnline()) return;
            if (overlay) player.sendActionBar(component); else player.sendMessage(component);
        });
    }

    private static SkinData readSkin(Player player) {
        if (player == null) return SkinData.EMPTY;
        try {
            Method getSkin = player.getClass().getMethod("getSkin");
            Object skin = getSkin.invoke(player);
            if (skin == null) return SkinData.EMPTY;
            Method texturesMethod = skin.getClass().getMethod("textures");
            Method signatureMethod = skin.getClass().getMethod("signature");
            Object textures = texturesMethod.invoke(skin);
            Object signature = signatureMethod.invoke(skin);
            return new SkinData(textures == null ? "" : textures.toString(),
                    signature == null ? "" : signature.toString());
        } catch (ReflectiveOperationException ignored) {
            return SkinData.EMPTY;
        }
    }

    private static String normalizeCommand(String command) {
        String value = command == null ? "" : command.trim();
        while (value.startsWith("/")) value = value.substring(1).trim();
        return value.isBlank() || value.length() > 256 ? null : value;
    }

    private static Pos clampInside(RegionBounds bounds,
                                   double x,
                                   double y,
                                   double z,
                                   float yaw,
                                   float pitch) {
        double safeX = Math.max(bounds.minX() + 0.01D, Math.min(bounds.maxX() + 0.99D, x));
        double safeZ = Math.max(bounds.minZ() + 0.01D, Math.min(bounds.maxZ() + 0.99D, z));
        return new Pos(safeX, y, safeZ, yaw, pitch);
    }

    private static double distanceToBounds(RegionBounds bounds, double x, double z) {
        double dx = x < bounds.minX() ? bounds.minX() - x : x > bounds.maxX() + 1.0D ? x - (bounds.maxX() + 1.0D) : 0.0D;
        double dz = z < bounds.minZ() ? bounds.minZ() - z : z > bounds.maxZ() + 1.0D ? z - (bounds.maxZ() + 1.0D) : 0.0D;
        return Math.hypot(dx, dz);
    }

    private static double distanceSquared(Pos a, Pos b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }

    private static ClientCommand backendClientCommand(ClientStatusPacket.Action action) {
        return switch (action) {
            case PERFORM_RESPAWN -> ClientCommand.RESPAWN;
            case REQUEST_STATS -> ClientCommand.STATS;
            default -> null;
        };
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static String simpleClassName(String name) {
        if (name == null || name.isBlank()) return "Bukkit Player";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    private final class BackendSessionListener extends SessionAdapter {
        private final BackendSession state;

        private BackendSessionListener(BackendSession state) {
            this.state = state;
        }

        @Override
        public void packetReceived(Session session, Packet packet) {
            if (!isTracked(state) || state.closing.get()) return;
            if (packet instanceof ClientboundUpdateTagsPacket tags) {
                // Capture configuration/play tags on the originating private session.
                state.paperItemTags = PaperRecipeIngredients.snapshot(tags.getTags());
                return;
            }
            if (packet instanceof ClientboundRegistryDataPacket registry) {
                if (registry.getRegistry().asString().equals("minecraft:jukebox_song")) {
                    state.jukeboxSongs = registry.getEntries().stream().map(entry -> entry.getId()).toList();
                }
                return;
            }
            if (packet instanceof ClientboundLoginPacket loginPacket) {
                state.backendEntityId = loginPacket.getEntityId();
                return;
            }
            if (packet instanceof ClientboundPlayerPositionPacket positionPacket) {
                handleBackendTeleport(state, session, positionPacket);
                return;
            }
            if (captureBackendEnvironment(state, packet)) return;
            if (capturePaperRecipes(state, packet)) return;
            if (relayLocalBlockEffects(state, packet)) return;
            if (handleNativeUseResponse(state, packet)) return;
            boolean controlling = isControllingSession(state);
            if (isBackendInventoryPacket(packet)) {
                // Record the response even if semantic authority has just moved.
                // Final handoff capture may be waiting for an inventory action
                // that was sent while this source session was still controlling.
                state.lastBackendInventoryPacketNanos.set(System.nanoTime());
                // Paper can send its initial window-0 inventory before the backend
                // session reaches the final ready marker. Accept it for the active
                // controlling session so the public player never starts with a stale
                // Minestom-owned inventory.
                if (controlling) relayBackendInventoryPacket(state, packet);
                return;
            }
            if (relayOrQueueBackendCoreStatePacket(state, packet, controlling)) {
                return;
            }
            if (relayOrQueueBackendLifecyclePacket(state, packet, controlling)) {
                return;
            }
            if (!controlling || state.activationInProgress.get() || !state.ready.get()) return;
            if (packet instanceof ClientboundOpenScreenPacket openScreenPacket) {
                openBackendContainer(state, openScreenPacket);
                return;
            }
            if (packet instanceof ClientboundSystemChatPacket chatPacket && config.backendPlayerForwardSystemChat) {
                sendFrontend(state.frontend, chatPacket.getContent(), chatPacket.isOverlay());
            }
        }

        @Override
        public void disconnected(DisconnectedEvent event) {
            onDisconnected(state, event);
        }
    }

    private static final class BackendSession {
        private final Player frontend;
        private final UUID playerId;
        private final ShardRoute route;
        private final String dimension;
        private final String sessionId;
        private final boolean admittedStandby;
        private final long createdAtMillis = System.currentTimeMillis();
        private final AtomicBoolean ready = new AtomicBoolean();
        private final AtomicBoolean verified = new AtomicBoolean();
        private final AtomicBoolean playerLoadedSent = new AtomicBoolean();
        private final AtomicBoolean closing = new AtomicBoolean();
        private final AtomicBoolean movementSuppressed = new AtomicBoolean();
        private final AtomicBoolean activationInProgress = new AtomicBoolean();
        private final AtomicBoolean respawnInProgress = new AtomicBoolean();
        private final AtomicBoolean respawnSourceSettled = new AtomicBoolean();
        private final AtomicBoolean respawnExtendedTimeoutScheduled = new AtomicBoolean();
        private final AtomicBoolean sameShardRespawnTeleportRequested = new AtomicBoolean();
        private final AtomicBoolean respawnAuthorityMoveStarted = new AtomicBoolean();
        private final AtomicBoolean commitRequested = new AtomicBoolean();
        private final AtomicBoolean commitStarted = new AtomicBoolean();
        private final AtomicBoolean backendContainerOpen = new AtomicBoolean();
        private final AtomicLong backendContainerGeneration = new AtomicLong();
        private final AtomicBoolean backendInventoryInitialized = new AtomicBoolean();
        private final AtomicLong backendInventoryRevision = new AtomicLong();
        private final AtomicLong lastPaperInventoryActionNanos = new AtomicLong();
        private final AtomicLong lastBackendInventoryPacketNanos = new AtomicLong();
        private final ConcurrentLinkedQueue<ServerPacket.Play> pendingLifecyclePackets = new ConcurrentLinkedQueue<>();
        private final PaperWorldEnvironment environment = new PaperWorldEnvironment();
        private final PaperRecipeState recipes = new PaperRecipeState();
        private volatile java.util.Map<Key, int[]> paperItemTags = java.util.Map.of();
        private final java.util.concurrent.ConcurrentSkipListMap<Integer, PendingNativeUse> pendingNativeUses = new java.util.concurrent.ConcurrentSkipListMap<>();
        private volatile BlockVec lastNativeMenuBlock;
        private ServerboundPlayerInputPacket lastSentInput;
        private volatile long lastNativeMenuUseNanos;
        private volatile BlockVec nativeCrafterBlock;
        private final AtomicLong crafterReadbackEpoch = new AtomicLong();
        private final AtomicLong crafterPropertyEpoch = new AtomicLong();
        private volatile List<Key> jukeboxSongs = List.of();
        private final AtomicBoolean missingJukeboxRegistryLogged = new AtomicBoolean();
        private volatile ClientboundSetHealthPacket pendingHealthPacket;
        private volatile org.geysermc.mcprotocollib.protocol.data.game.entity.player.GameMode pendingGameMode;
        private volatile ClientboundPlayerAbilitiesPacket pendingAbilitiesPacket;
        private volatile ClientboundSetEntityMotionPacket pendingMotionPacket;
        private volatile int backendContainerId = Integer.MIN_VALUE;
        private volatile int backendContainerType = -1;
        private volatile int backendContainerStateId;
        private volatile int backendContainerPlayerInventoryOffset = -1;
        private volatile Pos latestPosition;
        private volatile Pos backendPosition;
        private volatile Pos pendingTeleportTarget;
        private volatile Pos pendingRespawnTarget;
        private volatile Pos respawnFallbackTarget;
        private volatile Pos preRespawnPosition;
        private volatile Pos respawnTransferPosition;
        private volatile String pendingRespawnTargetShardId = "";
        private volatile boolean respawnTransferTarget;
        private volatile boolean latestOnGround;
        private volatile long teleportBarrierDeadlineMillis;
        private volatile int teleportReapplyCount;
        private volatile int backendEntityId = Integer.MIN_VALUE;
        private volatile long lastCandidateSeenMillis = System.currentTimeMillis();
        private volatile long commitRequestedAtMillis;
        private volatile String preparedFromShardId = "";
        private volatile String preparationTransferId = "";
        private volatile ClientSession client;
        private volatile BackendPlayerSessionOpenResponse openResponse;
        private volatile PlayerInventorySnapshot preparedInventory;
        private volatile PlayerLifecycleSnapshot preparedLifecycleState;

        private BackendSession(Player frontend,
                               ShardRoute route,
                               String dimension,
                               String sessionId,
                               Pos latestPosition,
                               boolean latestOnGround,
                               boolean admittedStandby) {
            this.frontend = frontend;
            this.playerId = frontend.getUuid();
            this.route = route;
            this.dimension = dimension;
            this.sessionId = sessionId;
            this.latestPosition = latestPosition;
            this.backendPosition = latestPosition;
            this.latestOnGround = latestOnGround;
            this.admittedStandby = admittedStandby;
        }
    }

    private record SkinData(String textures, String signature) {
        private static final SkinData EMPTY = new SkinData("", "");
    }
}

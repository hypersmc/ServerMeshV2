package com.servermesh.paper.blockentity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.blockentity.BlockEntityContainerSlots;
import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.common.blockentity.BlockEntityGuiState;
import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.blockentity.BlockEntityRequest;
import com.servermesh.common.blockentity.BlockEntityResponse;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.blockentity.BlockEntityUpdateRequest;
import com.servermesh.common.blockentity.BlockEntityUpdateResponse;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.item.PaperItemStackCodec;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.Container;
import org.bukkit.block.Crafter;
import org.bukkit.block.Furnace;
import org.bukkit.block.Sign;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemCraftResult;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public final class PaperBlockEntityService {
    @FunctionalInterface
    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }

    @FunctionalInterface
    public interface ChunkDirtyMarker {
        void mark(int chunkX, int chunkZ);
    }

    @FunctionalInterface
    public interface SilentBlockDataCommandDispatcher {
        boolean dispatch(org.bukkit.block.Block block, String command, String debugCategory);
    }

    @FunctionalInterface
    public interface BlockEntityDeltaPublisher {
        void publish(BlockEntityDelta delta);
    }

    @FunctionalInterface
    public interface BlockEntityRefreshScheduler {
        void schedule(org.bukkit.block.Block block, String reason);
    }

    private final Plugin plugin;
    private final ObjectMapper mapper;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final ChunkToucher chunkToucher;
    private final ChunkDirtyMarker chunkDirtyMarker;
    private final SilentBlockDataCommandDispatcher blockDataCommandDispatcher;
    private final AtomicLong blockEntityRevisionSequence;
    private final BlockEntityDeltaPublisher blockEntityDeltaPublisher;
    private final LongSupplier blockEntityDeltaSequence;
    private final BlockEntityRefreshScheduler brewingStandDeltaScheduler;
    private final BlockEntityRefreshScheduler crafterDeltaScheduler;
    private final LongConsumer beaconSelectionClearer;

    private final Map<Long, Long> blockEntityRevisions = new ConcurrentHashMap<>();
    private final Map<UUID, StoredEnderChest> enderChestStorage = new ConcurrentHashMap<>();
    private final Map<Long, Integer> crafterDisabledSlotMasks = new ConcurrentHashMap<>();
    private final Map<Long, Integer> furnaceMaxBurnTicksByPosition = new ConcurrentHashMap<>();

    public PaperBlockEntityService(
            Plugin plugin,
            ObjectMapper mapper,
            Supplier<PaperNodeConfig> configSupplier,
            Supplier<World> worldSupplier,
            ChunkToucher chunkToucher,
            ChunkDirtyMarker chunkDirtyMarker,
            SilentBlockDataCommandDispatcher blockDataCommandDispatcher,
            AtomicLong blockEntityRevisionSequence,
            BlockEntityDeltaPublisher blockEntityDeltaPublisher,
            LongSupplier blockEntityDeltaSequence,
            BlockEntityRefreshScheduler brewingStandDeltaScheduler,
            BlockEntityRefreshScheduler crafterDeltaScheduler,
            LongConsumer beaconSelectionClearer) {
        this.plugin = plugin;
        this.mapper = mapper;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.chunkToucher = chunkToucher;
        this.chunkDirtyMarker = chunkDirtyMarker;
        this.blockDataCommandDispatcher = blockDataCommandDispatcher;
        this.blockEntityRevisionSequence = blockEntityRevisionSequence;
        this.blockEntityDeltaPublisher = blockEntityDeltaPublisher;
        this.blockEntityDeltaSequence = blockEntityDeltaSequence;
        this.brewingStandDeltaScheduler = brewingStandDeltaScheduler;
        this.crafterDeltaScheduler = crafterDeltaScheduler;
        this.beaconSelectionClearer = beaconSelectionClearer;
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private void touchSimulationChunk(int chunkX, int chunkZ, String reason) {
        chunkToucher.touch(chunkX, chunkZ, reason);
    }

    private void markChunkDirty(int chunkX, int chunkZ) {
        chunkDirtyMarker.mark(chunkX, chunkZ);
    }

    public BlockEntityResponse blockEntity(BlockEntityRequest request) {
        if (request == null) {
            return BlockEntityResponse.fail("missing block entity request");
        }
        if (!config().ownsBlockStrict(request.blockX(), request.blockZ())) {
            return BlockEntityResponse.fail("block is outside Paper shard authority bounds: "
                    + request.blockX() + "," + request.blockZ());
        }
        World world = world();
        int chunkX = Math.floorDiv(request.blockX(), 16);
        int chunkZ = Math.floorDiv(request.blockZ(), 16);
        touchSimulationChunk(chunkX, chunkZ, "block-entity");
        if (config().loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        org.bukkit.block.Block block = world.getBlockAt(request.blockX(), request.blockY(), request.blockZ());
        BlockEntitySnapshot snapshot = block.getType() == Material.ENDER_CHEST
                ? enderChestSnapshot(block, request.playerId())
                : blockEntitySnapshot(block);
        if (snapshot == null) {
            return BlockEntityResponse.fail("block has no ServerMesh-supported block entity data: "
                    + block.getType().getKey());
        }
        return BlockEntityResponse.ok(snapshot);
    }

    private BlockEntitySnapshot enderChestSnapshot(org.bukkit.block.Block block, UUID playerId) {
        if (block == null || block.getType() != Material.ENDER_CHEST || playerId == null) {
            return null;
        }
        StoredEnderChest stored = storedEnderChest(playerId);
        return new BlockEntitySnapshot(
                config().shardId,
                config().dimension,
                block.getX(),
                block.getY(),
                block.getZ(),
                Material.ENDER_CHEST.getKey().toString(),
                List.of(),
                "black",
                false,
                null,
                BlockEntityContainerSlots.ENDER_CHEST_SIZE,
                stored.items(),
                System.currentTimeMillis(),
                stored.revision(),
                BlockEntityGuiState.EMPTY);
    }

    private BlockEntityUpdateResponse updateEnderChest(BlockEntityUpdateRequest request, org.bukkit.block.Block block, int chunkX, int chunkZ) {
        if (request.inventorySize() > 0 && request.inventorySize() > BlockEntityContainerSlots.ENDER_CHEST_SIZE) {
            return BlockEntityUpdateResponse.fail("gateway ender chest size " + request.inventorySize()
                    + " exceeds vanilla size " + BlockEntityContainerSlots.ENDER_CHEST_SIZE);
        }
        StoredEnderChest current = storedEnderChest(request.playerId());
        BlockEntitySnapshot currentSnapshot = enderChestSnapshot(block, request.playerId());
        String currentContentHash = contentHash(currentSnapshot);
        boolean staleRevision = request.baseRevision() > 0L && request.baseRevision() < current.revision();
        boolean hasBaseContentHash = request.baseContentHash() != null;
        boolean staleContents = hasBaseContentHash && !request.baseContentHash().equals(currentContentHash);
        if (staleContents || (staleRevision && !hasBaseContentHash)) {
            String reason = staleContents
                    ? "stale ender chest contents: gateway=" + request.baseContentHash() + " paper=" + currentContentHash
                    : "stale ender chest revision: gateway=" + request.baseRevision() + " paper=" + current.revision();
            return BlockEntityUpdateResponse.stale(currentSnapshot, reason);
        }
        String requestContentHash = contentHash(request.items(), request.guiState(), block.getType().getKey().toString());
        if (request.updateContentHash() != null && !request.updateContentHash().equals(requestContentHash)) {
            return BlockEntityUpdateResponse.fail("ender chest update content hash mismatch: gateway="
                    + request.updateContentHash() + " paper-decoded=" + requestContentHash);
        }
        ItemStack[] replacement = new ItemStack[BlockEntityContainerSlots.ENDER_CHEST_SIZE];
        for (BlockEntityItemSnapshot item : request.items() == null ? List.<BlockEntityItemSnapshot>of() : request.items()) {
            if (item == null || item.amount() <= 0) {
                continue;
            }
            if (item.slot() < 0 || item.slot() >= BlockEntityContainerSlots.ENDER_CHEST_SIZE) {
                return BlockEntityUpdateResponse.fail("ender chest slot " + item.slot() + " is outside 0..26");
            }
            ItemStack stack = PaperItemStackCodec.itemStackFromMeshPayload(item.item(), item.amount(), item.itemStackData(), item.itemData());
            if (stack == null || stack.getType().isAir()) {
                return BlockEntityUpdateResponse.fail("unknown/invalid Paper item material for mesh item key: " + item.item());
            }
            replacement[item.slot()] = stack;
        }
        long revision = blockEntityRevisionSequence.incrementAndGet();
        List<BlockEntityItemSnapshot> items = inventoryItemsFromArray(replacement, Material.ENDER_CHEST, BlockEntityContainerSlots.ENDER_CHEST_SIZE);
        StoredEnderChest updated = new StoredEnderChest(revision, items);
        enderChestStorage.put(request.playerId(), updated);
        saveEnderChest(request.playerId(), updated);
        markChunkDirty(chunkX, chunkZ);
        BlockEntitySnapshot snapshot = enderChestSnapshot(block, request.playerId());
        return BlockEntityUpdateResponse.ok(snapshot);
    }

    private StoredEnderChest storedEnderChest(UUID playerId) {
        if (playerId == null) {
            return StoredEnderChest.empty(blockEntityRevisionSequence.incrementAndGet());
        }
        return enderChestStorage.computeIfAbsent(playerId, this::loadEnderChest);
    }

    private StoredEnderChest loadEnderChest(UUID playerId) {
        File file = enderChestFile(playerId);
        if (file.isFile()) {
            try {
                StoredEnderChest loaded = mapper.readValue(file, StoredEnderChest.class);
                if (loaded != null) {
                    return loaded.normalized();
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Could not load ServerMesh ender chest for " + playerId + ": " + e.getMessage());
            }
        }
        return StoredEnderChest.empty(blockEntityRevisionSequence.incrementAndGet());
    }

    private void saveEnderChest(UUID playerId, StoredEnderChest stored) {
        if (playerId == null || stored == null) {
            return;
        }
        File file = enderChestFile(playerId);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            plugin.getLogger().warning("Could not create ServerMesh ender chest directory: " + parent);
            return;
        }
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(file, stored.normalized());
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save ServerMesh ender chest for " + playerId + ": " + e.getMessage());
        }
    }

    private File enderChestFile(UUID playerId) {
        return new File(new File(plugin.getDataFolder(), "enderchests"), playerId + ".json");
    }

    public BlockEntityUpdateResponse updateBlockEntity(BlockEntityUpdateRequest request) {
        if (request == null || request.playerId() == null) {
            return BlockEntityUpdateResponse.fail("missing block entity update request/player id");
        }
        if (!config().ownsBlockStrict(request.blockX(), request.blockZ())) {
            return BlockEntityUpdateResponse.fail("block is outside Paper shard authority bounds: "
                    + request.blockX() + "," + request.blockZ());
        }
        World world = world();
        int chunkX = Math.floorDiv(request.blockX(), 16);
        int chunkZ = Math.floorDiv(request.blockZ(), 16);
        touchSimulationChunk(chunkX, chunkZ, "block-entity-update");
        if (config().loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }

        org.bukkit.block.Block block = world.getBlockAt(request.blockX(), request.blockY(), request.blockZ());
        if (block.getType() == Material.ENDER_CHEST) {
            return updateEnderChest(request, block, chunkX, chunkZ);
        }
        org.bukkit.block.BlockState state = block.getState();
        if (!(state instanceof Container container) || !isBasicContainerMaterial(block.getType())) {
            return BlockEntityUpdateResponse.fail("block is not a supported ServerMesh container: " + block.getType().getKey());
        }

        Inventory inventory = container.getInventory();
        long currentRevision = currentBlockEntityRevision(block);
        BlockEntitySnapshot currentSnapshot = blockEntitySnapshot(block);
        String currentContentHash = contentHash(currentSnapshot);
        boolean staleRevision = request.baseRevision() > 0L && request.baseRevision() < currentRevision;
        boolean hasBaseContentHash = request.baseContentHash() != null;
        boolean staleContents = hasBaseContentHash && !request.baseContentHash().equals(currentContentHash);
        if (staleContents || (staleRevision && !hasBaseContentHash)) {
            String reason = staleContents
                    ? "stale container contents: gateway=" + request.baseContentHash() + " paper=" + currentContentHash
                    : "stale container revision: gateway=" + request.baseRevision() + " paper=" + currentRevision;
            return BlockEntityUpdateResponse.stale(currentSnapshot, reason);
        }
        BlockEntityGuiState requestedGuiState = request.guiState() == null || !request.guiState().isCrafter()
                ? (currentSnapshot == null ? BlockEntityGuiState.EMPTY : currentSnapshot.guiState())
                : request.guiState();
        String requestContentHash = contentHash(request.items(), requestedGuiState, block.getType().getKey().toString());
        if (request.updateContentHash() != null && !request.updateContentHash().equals(requestContentHash)) {
            return BlockEntityUpdateResponse.fail("container update content hash mismatch: gateway="
                    + request.updateContentHash() + " paper-decoded=" + requestContentHash);
        }
        String specialValidationError = validateSpecialContainerUpdate(block.getType(), currentSnapshot, request.items(), requestedGuiState);
        if (specialValidationError != null) {
            return BlockEntityUpdateResponse.fail(specialValidationError);
        }
        if (request.inventorySize() > 0 && request.inventorySize() > inventory.getSize()) {
            return BlockEntityUpdateResponse.fail("gateway inventory size " + request.inventorySize()
                    + " exceeds Paper container size " + inventory.getSize());
        }

        ItemStack[] replacement = new ItemStack[inventory.getSize()];
        for (BlockEntityItemSnapshot item : request.items()) {
            if (item == null || item.slot() < 0 || item.slot() >= inventory.getSize() || item.amount() <= 0) {
                continue;
            }
            String itemData = PaperItemStackCodec.normalizeIncomingContainerItemData(block.getType(), item.slot(), item.itemData(), item.item());
            ItemStack stack = PaperItemStackCodec.itemStackFromMeshPayload(item.item(), item.amount(), item.itemStackData(), itemData);
            if (stack == null || stack.getType().isAir()) {
                return BlockEntityUpdateResponse.fail("unknown/invalid Paper item material for mesh item key: " + item.item());
            }
            replacement[item.slot()] = stack;
        }

        applyContainerInventoryReplacement(block, inventory, replacement);
        if (!applyCrafterGuiState(block, requestedGuiState)) {
            return BlockEntityUpdateResponse.fail("crafter disabled-slot data could not be persisted");
        }

        markChunkDirty(chunkX, chunkZ);
        bumpBlockEntityRevision(block);
        BlockEntitySnapshot snapshot = blockEntitySnapshot(block);
        if (snapshot == null) {
            return BlockEntityUpdateResponse.fail("container update applied but no block entity snapshot could be built");
        }
        blockEntityDeltaPublisher.publish(BlockEntityDelta.upsert(
                config().shardId,
                blockEntityDeltaSequence.getAsLong(),
                snapshot,
                request.reason()));
        if (block.getType() == Material.BREWING_STAND) {
            brewingStandDeltaScheduler.schedule(block, request.reason() + "-brewing-processor-refresh");
        }
        if (block.getType() == Material.CRAFTER) {
            crafterDeltaScheduler.schedule(block, request.reason() + "-crafter-settled");
        }
        return BlockEntityUpdateResponse.ok(snapshot);
    }

    private void applyContainerInventoryReplacement(org.bukkit.block.Block block, Inventory inventory, ItemStack[] replacement) {
        if (block != null && block.getType() == Material.BREWING_STAND) {
            applyBrewingStandInventoryReplacement(block, inventory, replacement);
            return;
        }
        if (block != null && block.getType() == Material.CRAFTER) {
            applyCrafterInventoryReplacement(inventory, replacement);
            return;
        }

        inventory.clear();
        for (int slot = 0; slot < replacement.length; slot++) {
            if (replacement[slot] != null) {
                inventory.setItem(slot, replacement[slot]);
            }
        }
    }

    private void applyCrafterInventoryReplacement(Inventory inventory, ItemStack[] replacement) {
        if (inventory == null || replacement == null) {
            return;
        }
        int size = Math.min(BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE, Math.min(inventory.getSize(), replacement.length));
        for (int slot = 0; slot < size; slot++) {
            inventory.setItem(slot, replacement[slot]);
        }
    }

    private boolean applyCrafterGuiState(org.bukkit.block.Block block, BlockEntityGuiState requestedGuiState) {
        if (block == null || block.getType() != Material.CRAFTER) {
            return true;
        }
        if (requestedGuiState == null || !requestedGuiState.isCrafter()) {
            return true;
        }

        int requestedMask = requestedGuiState.crafterDisabledSlotsMask();
        long positionKey = positionKey(block.getX(), block.getY(), block.getZ());
        int currentMask = currentCrafterDisabledMask(block);
        Integer lastAppliedMask = crafterDisabledSlotMasks.get(positionKey);
        if (currentMask == requestedMask && (lastAppliedMask == null || lastAppliedMask == requestedMask)) {
            crafterDisabledSlotMasks.put(positionKey, requestedMask);
            return true;
        }

        // Use Paper's Crafter BlockState API as the primary and quiet persistence path.
        // Manual /data tests showed the same vanilla field as disabled_slots, but dispatching
        // /data modify from the plugin prints Minecraft command feedback to the Paper
        // console on some builds. The typed Paper API updates the real crafter block entity
        // without command feedback spam.
        try {
            org.bukkit.block.BlockState state = block.getState();
            if (!(state instanceof Crafter crafter)) {
                return false;
            }
            for (int slot = 0; slot < BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE; slot++) {
                boolean disabled = requestedGuiState.isCrafterSlotDisabled(slot);
                // Paper exposes this as setSlotDisabled, but on the tested 1.21.x build
                // the boolean parameter is inverted relative to the vanilla disabled_slots
                // block entity field. Passing true for only slot 8 produced disabled_slots
                // for every slot except slot 8 (actualMask=255 vs requestedMask=256).
                // Keep reads authoritative via isSlotDisabled/current block data, but invert
                // the write boolean so the resulting disabled_slots mask matches ServerMesh.
                crafter.setSlotDisabled(slot, !disabled);
            }
            if (!crafter.update(true, false)) {
                plugin.getLogger().warning("ServerMesh crafter disabled-slot update was rejected at "
                        + block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ());
                return false;
            }
            int afterMask = currentCrafterDisabledMask(block);
            if (afterMask != requestedMask) {
                plugin.getLogger().warning("ServerMesh crafter disabled-slot verification mismatch at "
                        + block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                        + " requestedMask=" + requestedMask + " actualMask=" + afterMask);
                return false;
            }
            crafterDisabledSlotMasks.put(positionKey, requestedMask);
            crafterDebugInfo("ServerMesh crafter disabled slots applied quietly at "
                    + block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                    + " mask=" + requestedMask);
            return true;
        } catch (Throwable e) {
            plugin.getLogger().warning("ServerMesh crafter disabled-slot update failed at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": " + e.getMessage());
            return false;
        }
    }

    private int currentCrafterDisabledMask(org.bukkit.block.Block block) {
        if (block == null || block.getType() != Material.CRAFTER) {
            return 0;
        }
        org.bukkit.block.BlockState state = block.getState();
        if (!(state instanceof Crafter crafter)) {
            return 0;
        }
        int mask = 0;
        for (int slot = 0; slot < BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE; slot++) {
            if (crafter.isSlotDisabled(slot)) {
                mask |= 1 << slot;
            }
        }
        return mask;
    }

    private boolean dispatchSilentBlockDataCommand(org.bukkit.block.Block block, String command, String debugCategory) {
        return blockDataCommandDispatcher.dispatch(block, command, debugCategory);
    }

    private void crafterDebugInfo(String message) {
        if (config() != null && config().crafterBlockDataDebug) {
            plugin.getLogger().info(message);
        }
    }

    private void applyBrewingStandInventoryReplacement(org.bukkit.block.Block block, Inventory inventory, ItemStack[] replacement) {
        BrewingStandSnapshot brewingState = captureBrewingStandSnapshot(block);

        // Brewing stands are stateful processors, not plain storage. Clearing the entire
        // inventory can abort/reset the live brew cycle on some Paper versions, so apply the
        // requested gateway state slot-by-slot. Only restore the processor countdown when a brew
        // was already active before this transaction. When a recipe is newly completed by this
        // transaction, Paper must be allowed to start the brew on its own next tick; restoring a
        // captured zero brew time here can leave the gateway with a visually instant/settled state.
        int size = Math.min(inventory.getSize(), replacement.length);
        for (int slot = 0; slot < size; slot++) {
            inventory.setItem(slot, replacement[slot]);
        }

        if (brewingState.active()) {
            restoreBrewingStandSnapshot(block, brewingState);
        }
    }

    private BrewingStandSnapshot captureBrewingStandSnapshot(org.bukkit.block.Block block) {
        if (block == null || !(block.getState() instanceof BrewingStand brewingStand)) {
            return BrewingStandSnapshot.EMPTY;
        }
        int brewingTime = Math.max(0, brewingStand.getBrewingTime());
        int fuelLevel = Math.max(0, brewingStand.getFuelLevel());
        int recipeBrewTime = 400;
        try {
            recipeBrewTime = Math.max(1, brewingStand.getRecipeBrewTime());
        } catch (Throwable ignored) {
            // Older/forked APIs can omit recipe brew time. Keep the vanilla default.
        }
        return new BrewingStandSnapshot(brewingTime, fuelLevel, recipeBrewTime);
    }

    private void restoreBrewingStandSnapshot(org.bukkit.block.Block block, BrewingStandSnapshot snapshot) {
        if (block == null || snapshot == null || !(block.getState() instanceof BrewingStand brewingStand)) {
            return;
        }
        try {
            brewingStand.setBrewingTime(snapshot.brewingTime());
        } catch (Throwable ignored) {
        }
        try {
            brewingStand.setFuelLevel(snapshot.fuelLevel());
        } catch (Throwable ignored) {
        }
        try {
            brewingStand.getClass().getMethod("setRecipeBrewTime", int.class).invoke(brewingStand, snapshot.recipeBrewTime());
        } catch (Throwable ignored) {
        }
        try {
            brewingStand.update(true, false);
        } catch (Throwable ignored) {
        }
    }

    private record BrewingStandSnapshot(int brewingTime, int fuelLevel, int recipeBrewTime) {
        static final BrewingStandSnapshot EMPTY = new BrewingStandSnapshot(0, 0, 400);

        boolean active() {
            return brewingTime > 0;
        }
    }

    public BlockEntitySnapshot blockEntitySnapshot(org.bukkit.block.Block block) {
        if (block == null) {
            return null;
        }
        Material material = block.getType();
        // Avoid registry-backed Material.isAir() in this full-chunk hot path.
        if (material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
            return null;
        }
        // Chunk snapshots visit every non-air block. Only signs and supported
        // containers need BlockState/revision data; reading ordinary terrain here
        // creates unnecessary BlockStates and revision entries for stone, dirt, etc.
        boolean supportedContainer = isBasicContainerMaterial(material);
        if (!supportsChunkSnapshotBlockEntity(material)) {
            return null;
        }
        String type = material.getKey().toString();
        org.bukkit.block.BlockState state = block.getState();
        long now = System.currentTimeMillis();
        long revision = currentBlockEntityRevision(block);

        if (state instanceof Sign sign) {
            String[] rawLines = sign.getLines();
            List<String> lines = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                lines.add(i < rawLines.length && rawLines[i] != null ? rawLines[i] : "");
            }
            String color = sign.getColor() == null ? "black" : sign.getColor().name().toLowerCase(Locale.ROOT);
            return new BlockEntitySnapshot(
                    config().shardId,
                    config().dimension,
                    block.getX(),
                    block.getY(),
                    block.getZ(),
                    type,
                    lines,
                    color,
                    sign.isGlowingText(),
                    null,
                    0,
                    List.of(),
                    now,
                    revision,
                    BlockEntityGuiState.EMPTY
            );
        }

        if (state instanceof Container container && supportedContainer) {
            Inventory inventory = container.getInventory();
            return new BlockEntitySnapshot(
                    config().shardId,
                    config().dimension,
                    block.getX(),
                    block.getY(),
                    block.getZ(),
                    type,
                    List.of(),
                    "black",
                    false,
                    container.getCustomName(),
                    BlockEntityContainerSlots.storageSize(type, inventory.getSize()),
                    inventoryItems(block, inventory),
                    now,
                    revision,
                    guiStateForBlockState(state, block.getType())
            );
        }

        return null;
    }

    private long currentBlockEntityRevision(org.bukkit.block.Block block) {
        if (block == null) {
            return 0L;
        }
        return currentBlockEntityRevision(block.getX(), block.getY(), block.getZ());
    }

    private long currentBlockEntityRevision(int x, int y, int z) {
        return blockEntityRevisions.computeIfAbsent(positionKey(x, y, z), ignored -> blockEntityRevisionSequence.incrementAndGet());
    }

    public long bumpBlockEntityRevision(org.bukkit.block.Block block) {
        if (block == null) {
            return 0L;
        }
        return blockEntityRevisions.compute(positionKey(block.getX(), block.getY(), block.getZ()),
                (ignored, previous) -> blockEntityRevisionSequence.incrementAndGet());
    }


    public void recordFurnaceBurn(org.bukkit.block.Block block, int burnTime) {
        if (block == null) {
            return;
        }
        furnaceMaxBurnTicksByPosition.put(
                positionKey(block.getX(), block.getY(), block.getZ()),
                Math.max(0, burnTime));
    }

    public void removeBlockEntityRevision(int x, int y, int z) {
        long key = positionKey(x, y, z);
        blockEntityRevisions.remove(key);
        if (beaconSelectionClearer != null) {
            beaconSelectionClearer.accept(key);
        }
        furnaceMaxBurnTicksByPosition.remove(key);
    }

    private static long positionKey(int x, int y, int z) {
        long key = ((long) x & 0x3FFFFFFL) << 38;
        key |= ((long) z & 0x3FFFFFFL) << 12;
        key |= (long) y & 0xFFFL;
        return key;
    }

    private BlockEntityGuiState guiStateForBlockState(org.bukkit.block.BlockState state, Material material) {
        if (state instanceof Furnace furnace) {
            int burnTime = unsignedShort(furnace.getBurnTime());
            int maxBurnTime = furnaceMaxBurnTime(furnace, material, burnTime);
            int cookTime = unsignedShort(furnace.getCookTime());
            int cookTimeTotal = Math.max(0, furnace.getCookTimeTotal());
            String kind = material == Material.BLAST_FURNACE ? "blast_furnace"
                    : material == Material.SMOKER ? "smoker"
                    : "furnace";
            return new BlockEntityGuiState(kind, burnTime, maxBurnTime, cookTime, cookTimeTotal, 0, 0, 0);
        }
        if (state instanceof BrewingStand brewingStand) {
            int brewingTime = Math.max(0, brewingStand.getBrewingTime());
            int fuelLevel = Math.max(0, brewingStand.getFuelLevel());
            int recipeBrewTime = 400;
            try {
                recipeBrewTime = Math.max(1, brewingStand.getRecipeBrewTime());
            } catch (Throwable ignored) {
                // Older/forked APIs can omit recipe brew time. The vanilla default is 400 ticks.
            }
            return BlockEntityGuiState.brewingStand(brewingTime, fuelLevel, recipeBrewTime);
        }
        if (state instanceof Crafter crafter) {
            int disabledMask = 0;
            for (int slot = 0; slot < BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE; slot++) {
                if (crafter.isSlotDisabled(slot)) {
                    disabledMask |= 1 << slot;
                }
            }
            return BlockEntityGuiState.crafter(disabledMask, crafter.isTriggered());
        }
        return BlockEntityGuiState.EMPTY;
    }

    private int furnaceMaxBurnTime(Furnace furnace, Material material, int burnTime) {
        if (burnTime <= 0) {
            furnaceMaxBurnTicksByPosition.remove(positionKey(furnace.getX(), furnace.getY(), furnace.getZ()));
            return 0;
        }
        long key = positionKey(furnace.getX(), furnace.getY(), furnace.getZ());
        Integer remembered = furnaceMaxBurnTicksByPosition.get(key);
        if (remembered != null && remembered >= burnTime) {
            return remembered;
        }
        int estimated = estimateFuelBurnTicks(furnace.getInventory().getFuel() == null
                ? null
                : furnace.getInventory().getFuel().getType());
        int max = Math.max(burnTime, estimated);
        furnaceMaxBurnTicksByPosition.put(key, max);
        return max;
    }

    private int estimateFuelBurnTicks(Material material) {
        if (material == null || material.isAir()) {
            return 0;
        }
        String key = material.getKey().toString();
        if (material == Material.LAVA_BUCKET) return 20_000;
        if (material == Material.COAL_BLOCK) return 16_000;
        if (material == Material.BLAZE_ROD) return 2_400;
        if (material == Material.COAL || material == Material.CHARCOAL) return 1_600;
        if (material == Material.DRIED_KELP_BLOCK) return 4_001;
        if (material == Material.BAMBOO) return 50;
        if (material == Material.STICK) return 100;
        if (material == Material.SCAFFOLDING) return 50;
        if (material == Material.BOWL) return 100;
        if (material == Material.WOODEN_AXE || material == Material.WOODEN_HOE
                || material == Material.WOODEN_PICKAXE || material == Material.WOODEN_SHOVEL
                || material == Material.WOODEN_SWORD) return 200;
        if (material == Material.BOW || material == Material.FISHING_ROD || material == Material.LADDER) return 300;
        if (material == Material.CROSSBOW) return 300;
        if (key.contains("_boat") || key.contains("_chest_boat")) return 1_200;
        if (key.contains("_log") || key.contains("_wood") || key.contains("_stem") || key.contains("_hyphae")) return 300;
        if (key.contains("planks") || key.contains("_slab") || key.contains("_stairs")
                || key.contains("_fence") || key.contains("_fence_gate") || key.contains("_door")
                || key.contains("_trapdoor") || key.contains("_button") || key.contains("_pressure_plate")) return 300;
        if (key.contains("sign") || key.contains("banner") || key.contains("sapling")) return 200;
        return 200;
    }

    private int unsignedShort(short value) {
        return Math.max(0, value);
    }

    private List<BlockEntityItemSnapshot> inventoryItems(org.bukkit.block.Block block, Inventory inventory) {
        if (inventory == null) {
            return List.of();
        }
        Material containerMaterial = block == null ? null : block.getType();
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        ItemStack[] contents = inventory.getContents();
        int storageSize = BlockEntityContainerSlots.storageSize(containerMaterial == null ? null : containerMaterial.getKey().toString(), inventory.getSize());
        for (int slot = 0; slot < Math.min(storageSize, contents.length); slot++) {
            BlockEntityItemSnapshot snapshot = PaperItemStackCodec.itemSnapshotForStack(slot, contents[slot], containerMaterial);
            if (snapshot != null) {
                items.add(snapshot);
            }
        }
        if (containerMaterial == Material.CRAFTER) {
            ItemStack preview = computeCrafterResultPreview(block, inventory);
            BlockEntityItemSnapshot previewSnapshot = PaperItemStackCodec.itemSnapshotForStack(BlockEntityContainerSlots.CRAFTER_RESULT_PREVIEW_LOGICAL_SLOT, preview, containerMaterial);
            if (previewSnapshot != null) {
                items.add(new BlockEntityItemSnapshot(
                        previewSnapshot.slot(),
                        previewSnapshot.item(),
                        previewSnapshot.amount(),
                        previewSnapshot.displayName(),
                        previewSnapshot.itemStackData(),
                        PaperItemStackCodec.appendStructuredItemData(previewSnapshot.itemData(), "role=crafter_preview")));
            }
        }
        return items;
    }

    private List<BlockEntityItemSnapshot> inventoryItemsFromArray(ItemStack[] contents, Material containerMaterial, int storageSize) {
        if (contents == null || storageSize <= 0) {
            return List.of();
        }
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        for (int slot = 0; slot < Math.min(storageSize, contents.length); slot++) {
            BlockEntityItemSnapshot snapshot = PaperItemStackCodec.itemSnapshotForStack(slot, contents[slot], containerMaterial);
            if (snapshot != null) {
                items.add(snapshot);
            }
        }
        return items;
    }

    private ItemStack computeCrafterResultPreview(org.bukkit.block.Block block, Inventory inventory) {
        if (block == null || inventory == null || block.getType() != Material.CRAFTER) {
            return null;
        }
        ItemStack[] matrix = crafterCraftingMatrix(block, inventory);

        // First use the non-mutating recipe lookup. Paper/Bukkit documents this exact 3x3 matrix
        // contract for getCraftingRecipe, so the preview stays Paper-owned without consuming or
        // modifying the crafter contents.
        try {
            Recipe recipe = Bukkit.getCraftingRecipe(copyCraftingMatrix(matrix), block.getWorld());
            ItemStack result = recipe == null ? null : recipe.getResult();
            if (isCraftingPreviewResult(result)) {
                return result.clone();
            }
        } catch (Throwable e) {
            plugin.getLogger().fine("Crafter preview getCraftingRecipe lookup failed at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": " + e.getMessage());
        }

        // Fallback for Paper forks where getCraftingRecipe can miss plugin/event adjusted outputs.
        // craftItemResult still returns a result object instead of applying anything to the block.
        try {
            ItemCraftResult craftResult = Bukkit.craftItemResult(copyCraftingMatrix(matrix), block.getWorld());
            ItemStack result = craftResult == null ? null : craftResult.getResult();
            if (isCraftingPreviewResult(result)) {
                return result.clone();
            }
        } catch (Throwable e) {
            plugin.getLogger().fine("Crafter preview craftItemResult lookup failed at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": " + e.getMessage());
        }

        // Last resort: use the direct crafted item helper. It returns AIR when no recipe exists.
        try {
            ItemStack result = Bukkit.craftItem(copyCraftingMatrix(matrix), block.getWorld());
            if (isCraftingPreviewResult(result)) {
                return result.clone();
            }
        } catch (Throwable e) {
            plugin.getLogger().fine("Crafter preview craftItem lookup failed at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": " + e.getMessage());
        }
        return null;
    }

    private ItemStack[] crafterCraftingMatrix(org.bukkit.block.Block block, Inventory inventory) {
        ItemStack[] matrix = new ItemStack[BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE];
        for (int slot = 0; slot < matrix.length; slot++) {
            if (isCrafterSlotDisabled(block, slot)) {
                matrix[slot] = null;
                continue;
            }
            ItemStack item = slot < inventory.getSize() ? inventory.getItem(slot) : null;
            matrix[slot] = item == null || item.getType().isAir() ? null : item.clone();
        }
        return matrix;
    }

    private ItemStack[] copyCraftingMatrix(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE];
        if (source == null) {
            return copy;
        }
        for (int i = 0; i < Math.min(copy.length, source.length); i++) {
            copy[i] = source[i] == null ? null : source[i].clone();
        }
        return copy;
    }

    private boolean isCraftingPreviewResult(ItemStack result) {
        return result != null && !result.getType().isAir() && result.getAmount() > 0;
    }

    private boolean isCrafterSlotDisabled(org.bukkit.block.Block block, int slot) {
        if (block == null || slot < 0 || slot >= BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE) {
            return false;
        }
        try {
            Object state = block.getState();
            Object value = state.getClass().getMethod("isSlotDisabled", int.class).invoke(state, slot);
            return value instanceof Boolean bool && bool;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static List<BlockEntityItemSnapshot> writableSnapshotItems(BlockEntitySnapshot snapshot) {
        return BlockEntityContainerSlots.writableItems(snapshot);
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

    private String validateSpecialContainerUpdate(Material material, BlockEntitySnapshot currentSnapshot, List<BlockEntityItemSnapshot> requestedItems, BlockEntityGuiState requestedGuiState) {
        if (material == null) {
            return "missing container material";
        }
        if (isFurnaceLikeContainer(material)) {
            BlockEntityItemSnapshot requestedOutput = itemAtSlot(requestedItems, 2);
            BlockEntityItemSnapshot currentOutput = itemAtSlot(currentSnapshot == null ? List.of() : currentSnapshot.items(), 2);
            if (!isEmptyMeshItem(requestedOutput) && !sameMeshItem(requestedOutput, currentOutput)) {
                return material.getKey() + " output slot is Paper-generated and cannot be overwritten through ServerMesh";
            }
        }
        if (material == Material.CRAFTER) {
            BlockEntityGuiState crafterState = requestedGuiState == null || !requestedGuiState.isCrafter()
                    ? (currentSnapshot == null ? BlockEntityGuiState.EMPTY : currentSnapshot.guiState())
                    : requestedGuiState;
            for (BlockEntityItemSnapshot item : requestedItems == null ? List.<BlockEntityItemSnapshot>of() : requestedItems) {
                if (item != null && item.slot() >= BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE && item.amount() > 0) {
                    return "crafter result/preview slot is Paper-generated and cannot be written through ServerMesh";
                }
                if (item != null && item.amount() > 0 && crafterState.isCrafterSlotDisabled(item.slot())) {
                    return "crafter slot " + item.slot() + " is disabled and cannot receive items through ServerMesh";
                }
            }
        }
        if (material == Material.BREWING_STAND) {
            for (int slot = 0; slot <= 2; slot++) {
                BlockEntityItemSnapshot bottle = itemAtSlot(requestedItems, slot);
                if (!isEmptyMeshItem(bottle) && !PaperItemStackCodec.isPotionBottleItem(bottle.item())) {
                    return "brewing stand bottle slot " + slot + " only accepts potion/bottle items through ServerMesh";
                }
            }
            BlockEntityItemSnapshot ingredient = itemAtSlot(requestedItems, 3);
            if (!isEmptyMeshItem(ingredient) && !PaperItemStackCodec.isBrewingIngredientItem(ingredient.item())) {
                return "brewing stand ingredient slot only accepts brewing ingredients through ServerMesh";
            }
            BlockEntityItemSnapshot fuel = itemAtSlot(requestedItems, 4);
            if (!isEmptyMeshItem(fuel) && !PaperItemStackCodec.isMaterialKey(fuel.item(), Material.BLAZE_POWDER)) {
                return "brewing stand fuel slot only accepts blaze powder through ServerMesh";
            }
        }
        return null;
    }

    private boolean isFurnaceLikeContainer(Material material) {
        return material == Material.FURNACE || material == Material.BLAST_FURNACE || material == Material.SMOKER;
    }

    private BlockEntityItemSnapshot itemAtSlot(List<BlockEntityItemSnapshot> items, int slot) {
        if (items == null) {
            return null;
        }
        for (BlockEntityItemSnapshot item : items) {
            if (item != null && item.slot() == slot && item.amount() > 0 && item.item() != null && !item.item().equalsIgnoreCase("minecraft:air")) {
                return item;
            }
        }
        return null;
    }

    private boolean isEmptyMeshItem(BlockEntityItemSnapshot item) {
        return item == null || item.amount() <= 0 || item.item() == null || item.item().equalsIgnoreCase("minecraft:air");
    }

    private boolean sameMeshItem(BlockEntityItemSnapshot left, BlockEntityItemSnapshot right) {
        if (isEmptyMeshItem(left) && isEmptyMeshItem(right)) {
            return true;
        }
        if (isEmptyMeshItem(left) || isEmptyMeshItem(right)) {
            return false;
        }
        return left.amount() == right.amount()
                && PaperItemStackCodec.safeLower(left.item()).equals(PaperItemStackCodec.safeLower(right.item()))
                && PaperItemStackCodec.safeString(left.displayName()).equals(PaperItemStackCodec.safeString(right.displayName()))
                && PaperItemStackCodec.safeString(left.itemStackData()).equals(PaperItemStackCodec.safeString(right.itemStackData()))
                && PaperItemStackCodec.safeString(left.itemData()).equals(PaperItemStackCodec.safeString(right.itemData()));
    }

    /** Exactly the material filter used by blockEntitySnapshot during full-chunk capture.
     * This lets the chunk scanner avoid creating a live Bukkit Block for
     * ordinary stone/dirt/terrain while retaining all supported containers,
     * signs and their associated live BlockState/revision handling.
     */
    public boolean supportsChunkSnapshotBlockEntity(Material material) {
        return material != null
                && (isBasicContainerMaterial(material) || material.name().endsWith("_SIGN"));
    }

    private boolean isBasicContainerMaterial(Material material) {
        return isMeshInventoryContainerMaterial(material);
    }

    public boolean isMeshInventoryContainerMaterial(Material material) {
        return material == Material.CHEST
                || material == Material.TRAPPED_CHEST
                || material == Material.BARREL
                || material == Material.SHULKER_BOX
                || material == Material.WHITE_SHULKER_BOX
                || material == Material.ORANGE_SHULKER_BOX
                || material == Material.MAGENTA_SHULKER_BOX
                || material == Material.LIGHT_BLUE_SHULKER_BOX
                || material == Material.YELLOW_SHULKER_BOX
                || material == Material.LIME_SHULKER_BOX
                || material == Material.PINK_SHULKER_BOX
                || material == Material.GRAY_SHULKER_BOX
                || material == Material.LIGHT_GRAY_SHULKER_BOX
                || material == Material.CYAN_SHULKER_BOX
                || material == Material.PURPLE_SHULKER_BOX
                || material == Material.BLUE_SHULKER_BOX
                || material == Material.BROWN_SHULKER_BOX
                || material == Material.GREEN_SHULKER_BOX
                || material == Material.RED_SHULKER_BOX
                || material == Material.BLACK_SHULKER_BOX
                || material == Material.FURNACE
                || material == Material.BLAST_FURNACE
                || material == Material.SMOKER
                || material == Material.BREWING_STAND
                || material == Material.HOPPER
                || material == Material.DISPENSER
                || material == Material.DROPPER
                || material == Material.CRAFTER;
    }

    private record StoredEnderChest(long revision, List<BlockEntityItemSnapshot> items) {
        static StoredEnderChest empty(long revision) {
            return new StoredEnderChest(Math.max(1L, revision), List.of());
        }

        StoredEnderChest normalized() {
            return new StoredEnderChest(Math.max(1L, revision), items == null ? List.of() : List.copyOf(items));
        }
    }
}

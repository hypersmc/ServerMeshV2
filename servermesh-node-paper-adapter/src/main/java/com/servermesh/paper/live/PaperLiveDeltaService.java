package com.servermesh.paper.live;

import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.BlockDelta;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import com.servermesh.nodeapi.transport.PersistentNodeStatusClient;
import com.servermesh.paper.blockentity.PaperBlockEntityService;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.entity.PaperEntityService;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Publishes and schedules live block/block-entity deltas for the gateway.
 */
public final class PaperLiveDeltaService {
    private final Plugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final Supplier<PersistentNodeStatusClient> transportSupplier;
    private final Supplier<PaperBlockEntityService> blockEntitiesSupplier;
    private final Supplier<PaperEntityService> entitiesSupplier;
    private final BiConsumer<Integer, Integer> chunkDirtyMarker;
    private final AtomicLong blockDeltaSequence = new AtomicLong();
    private final AtomicLong blockEntityDeltaSequence = new AtomicLong();

    public PaperLiveDeltaService(
            Plugin plugin,
            Supplier<PaperNodeConfig> configSupplier,
            Supplier<World> worldSupplier,
            Supplier<PersistentNodeStatusClient> transportSupplier,
            Supplier<PaperBlockEntityService> blockEntitiesSupplier,
            Supplier<PaperEntityService> entitiesSupplier,
            BiConsumer<Integer, Integer> chunkDirtyMarker
    ) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.transportSupplier = transportSupplier;
        this.blockEntitiesSupplier = blockEntitiesSupplier;
        this.entitiesSupplier = entitiesSupplier;
        this.chunkDirtyMarker = chunkDirtyMarker;
    }

    public long blockDeltaSequence() {
        return blockDeltaSequence.get();
    }

    public long blockEntityDeltaSequence() {
        return blockEntityDeltaSequence.get();
    }

    public long nextBlockEntityDeltaSequence() {
        return blockEntityDeltaSequence.incrementAndGet();
    }

    public void scheduleContainerDeltaFromInventory(Inventory inventory, String reason) {
        if (inventory == null || inventory.getHolder() == null) {
            return;
        }
        Object holder = inventory.getHolder();
        PaperBlockEntityService blockEntities = blockEntities();
        if (holder instanceof Container container && blockEntities.isMeshInventoryContainerMaterial(container.getType())) {
            org.bukkit.block.Block block = container.getBlock();
            markChunkDirty(block.getChunk().getX(), block.getChunk().getZ());
            scheduleLiveBlockEntityDelta(block, reason);
        }
    }

    public void scheduleContainerDeltaFromBlock(org.bukkit.block.Block block, String reason) {
        if (block == null) {
            return;
        }
        org.bukkit.block.BlockState state = block.getState();
        PaperBlockEntityService blockEntities = blockEntities();
        if (state instanceof Container container && blockEntities.isMeshInventoryContainerMaterial(container.getType())) {
            markChunkDirty(block.getChunk().getX(), block.getChunk().getZ());
            scheduleLiveBlockEntityDelta(block, reason);
        }
    }

    public void scheduleCrafterDeltaIfPresent(org.bukkit.block.Block block, String reason) {
        if (block == null || block.getType() != Material.CRAFTER) {
            return;
        }
        markChunkDirty(block.getChunk().getX(), block.getChunk().getZ());
        scheduleLiveBlockEntityDelta(block, reason);
        scheduleLiveBlockEntityDeltaAfter(block, reason + "-settled-2t", 2L);
        PaperEntityService entities = entitiesSupplier.get();
        if (entities != null) {
            entities.scheduleNearbyItemEntityDeltas(block.getX(), block.getY(), block.getZ(), reason + "-items");
        }
    }

    public void schedulePhysicsResync(int x, int y, int z, String reason) {
        PaperNodeConfig config = config();
        if (!config.liveBlockDeltasEnabled) {
            return;
        }
        int[] delays = {1, 3, 8, 20};
        for (int delay : delays) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                World world = world();
                for (int yy = Math.max(world.getMinHeight(), y - 8); yy <= Math.min(world.getMaxHeight() - 1, y + 2); yy++) {
                    org.bukkit.block.Block current = world.getBlockAt(x, yy, z);
                    if (!config().ownsBlockStrict(current.getX(), current.getZ())) continue;
                    markChunkDirty(current.getChunk().getX(), current.getChunk().getZ());
                    publishBlockDelta(current.getX(), current.getY(), current.getZ(), blockDataKey(current), reason);
                }
            }, delay);
        }
    }

    public void scheduleLiveBlockDelta(org.bukkit.block.Block block, String reason) {
        PaperNodeConfig config = config();
        if (!config.liveBlockDeltasEnabled || block == null) {
            return;
        }
        int blockX = block.getX();
        int y = block.getY();
        int blockZ = block.getZ();
        if (!config.ownsBlockStrict(blockX, blockZ)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            org.bukkit.block.Block current = world().getBlockAt(blockX, y, blockZ);
            publishBlockDelta(blockX, y, blockZ, blockDataKey(current), reason);
        });
    }

    public void scheduleBrewingStandBlockEntityDeltas(org.bukkit.block.Block block, String reason) {
        scheduleLiveBlockEntityDelta(block, reason);
        scheduleLiveBlockEntityDeltaAfter(block, reason + "-settled-2t", 2L);
        scheduleLiveBlockEntityDeltaAfter(block, reason + "-settled-8t", 8L);
    }

    public void scheduleLiveBlockEntityDeltaAfter(org.bukkit.block.Block block, String reason, long delayTicks) {
        PaperNodeConfig config = config();
        if (!config.liveBlockDeltasEnabled || block == null) {
            return;
        }
        int blockX = block.getX();
        int y = block.getY();
        int blockZ = block.getZ();
        if (!config.ownsBlockStrict(blockX, blockZ)) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            org.bukkit.block.Block current = world().getBlockAt(blockX, y, blockZ);
            scheduleLiveBlockEntityDelta(current, reason);
        }, Math.max(1L, delayTicks));
    }

    public void scheduleLiveBlockEntityDelta(org.bukkit.block.Block block, String reason) {
        PaperNodeConfig config = config();
        if (!config.liveBlockDeltasEnabled || block == null) {
            return;
        }
        int blockX = block.getX();
        int y = block.getY();
        int blockZ = block.getZ();
        if (!config.ownsBlockStrict(blockX, blockZ)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            PaperBlockEntityService blockEntities = blockEntities();
            org.bukkit.block.Block current = world().getBlockAt(blockX, y, blockZ);
            BlockEntitySnapshot snapshot = blockEntities.blockEntitySnapshot(current);
            if (snapshot != null) {
                blockEntities.bumpBlockEntityRevision(current);
                snapshot = blockEntities.blockEntitySnapshot(current);
                publishBlockEntityDelta(BlockEntityDelta.upsert(config().shardId, nextBlockEntityDeltaSequence(), snapshot, reason));
            }
        });
    }

    public void publishBlockEntityDelta(BlockEntityDelta delta) {
        PaperNodeConfig config = config();
        PersistentNodeStatusClient transport = transportSupplier.get();
        if (!config.liveBlockDeltasEnabled || transport == null || delta == null) {
            return;
        }
        if (!config.ownsBlockStrict(delta.blockX(), delta.blockZ())) {
            return;
        }
        boolean sent = transport.push(MeshNodeEndpoints.BLOCK_ENTITY_DELTA, delta);
        if (config.liveBlockDeltasDebug) {
            plugin.getLogger().info("live block entity delta " + (sent ? "sent" : "dropped")
                    + " action=" + delta.action()
                    + " at " + delta.blockX() + "," + delta.blockY() + "," + delta.blockZ()
                    + " reason=" + delta.reason());
        }
    }

    public BlockDelta publishBlockDelta(int blockX, int y, int blockZ, String materialKey, String reason) {
        PaperNodeConfig config = config();
        PersistentNodeStatusClient transport = transportSupplier.get();
        if (!config.ownsBlockStrict(blockX, blockZ)) {
            return null;
        }
        // Capture a versioned state even when push transport is temporarily
        // down: the RPC reply can still authoritatively reconcile the client.
        // Never publish anything if the live bridge is disabled.
        if (!config.liveBlockDeltasEnabled) {
            return null;
        }
        BlockDelta delta = new BlockDelta(
                config.shardId,
                config.dimension,
                blockDeltaSequence.incrementAndGet(),
                blockX,
                y,
                blockZ,
                materialKey,
                reason,
                System.currentTimeMillis()
        );
        boolean sent = transport != null && transport.push(MeshNodeEndpoints.BLOCK_DELTA, delta);
        if (config.liveBlockDeltasDebug) {
            plugin.getLogger().info("live block delta " + (sent ? "sent" : "dropped") + " "
                    + materialKey + " at " + blockX + "," + y + "," + blockZ + " reason=" + reason);
        }
        return delta;
    }

    public static String blockDataKey(org.bukkit.block.Block block) {
        return block.getBlockData().getAsString(true);
    }

    private void markChunkDirty(int chunkX, int chunkZ) {
        if (chunkDirtyMarker != null) {
            chunkDirtyMarker.accept(chunkX, chunkZ);
        }
    }

    private PaperBlockEntityService blockEntities() {
        return blockEntitiesSupplier.get();
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }
}

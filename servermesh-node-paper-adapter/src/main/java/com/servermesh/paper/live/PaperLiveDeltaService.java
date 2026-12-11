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

import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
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
    private record PhysicsPosition(int x, int y, int z) {}
    private static final int PHYSICS_QUEUE_LIMIT = 8192;
    private static final int PHYSICS_TICK_BUDGET = 512;
    private static final int[][] PHYSICS_NEIGHBORS = {{0,0,0},{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    // Physics events and scheduled drains run on Paper's primary thread.
    private final LinkedHashSet<PhysicsPosition> pendingPhysics = new LinkedHashSet<>();
    private boolean physicsDrainScheduled;
    private final PistonDeltaHold<PhysicsPosition> pistonDeltaHold = new PistonDeltaHold<>();
    private long lastPhysicsOverflowMillis;
    private final Map<PhysicsPosition, String> recentPublishedStates = java.util.Collections.synchronizedMap(
            new LinkedHashMap<>(16384, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<PhysicsPosition, String> eldest) {
                    return size() > 16384;
                }
            });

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

    /**
     * Capture final authoritative states after vanilla physics. Coalesce bursts
     * per position and never load chunks or publish outside local ownership.
     */
    public void schedulePhysicsNeighborhood(org.bukkit.block.Block block) {
        if (block == null || !config().liveBlockDeltasEnabled || block.getWorld() != world()) return;
        for (int[] offset : PHYSICS_NEIGHBORS) {
            queuePhysicsPosition(block.getX() + offset[0], block.getY() + offset[1], block.getZ() + offset[2]);
        }
    }

    /** Capture settled stair shapes after Paper has updated all horizontal neighbors. */
    public void scheduleSettledStairs(org.bukkit.block.Block block) {
        if (block == null || block.getWorld() != world() || !config().liveBlockDeltasEnabled) return;
        int x = block.getX(), y = block.getY(), z = block.getZ();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!config().liveBlockDeltasEnabled) return;
            World world = world();
            for (int[] offset : PHYSICS_NEIGHBORS) {
                if (offset[1] != 0) continue;
                int xx = x + offset[0], zz = z + offset[2];
                if (!config().ownsBlockStrict(xx, zz)
                        || !world.isChunkLoaded(Math.floorDiv(xx, 16), Math.floorDiv(zz, 16))) continue;
                var neighbor = world.getBlockAt(xx, y, zz);
                if (neighbor.getBlockData() instanceof org.bukkit.block.data.type.Stairs) {
                    // A forced final state repairs stale client shapes even if the
                    // same state was already published while prediction was pending.
                    markChunkDirty(Math.floorDiv(xx, 16), Math.floorDiv(zz, 16));
                    publishBlockDelta(xx, y, zz, blockDataKey(neighbor), "paper-settled-stair-shape");
                }
            }
        }, 2L);
    }

    /**
     * Native piston actions create client-side moving block entities. Do not send
     * independent block corrections for the affected coordinates until Paper settles.
     * The same hold also covers versioned native interaction readbacks.
     */
    public void schedulePistonAnimation(org.bukkit.block.Block base,
                                        java.util.List<org.bukkit.block.Block> moved, boolean extending) {
        if (!config().liveBlockDeltasEnabled || base.getWorld() != world()
                || !config().ownsBlockStrict(base.getX(), base.getZ())
                || !(base.getBlockData() instanceof org.bukkit.block.data.Directional directional)) return;
        var facing = directional.getFacing();
        var movement = extending ? facing : facing.getOppositeFace();
        var positions = new LinkedHashSet<PhysicsPosition>();
        addPistonPosition(positions, base);
        addPistonPosition(positions, base.getRelative(facing));
        for (var block : moved) {
            addPistonPosition(positions, block);
            addPistonPosition(positions, block.getRelative(movement));
        }
        if (positions.isEmpty()) return;
        long generation = pistonDeltaHold.begin(positions);
        for (var pos : positions) markChunkDirty(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16));
        Bukkit.getScheduler().runTaskLater(plugin, () -> flushPistonPositions(positions, generation, 0), 4L);
    }

    private void addPistonPosition(LinkedHashSet<PhysicsPosition> positions, org.bukkit.block.Block block) {
        if (block.getY() >= world().getMinHeight() && block.getY() < world().getMaxHeight()
                && config().ownsBlockStrict(block.getX(), block.getZ())
                && world().isChunkLoaded(Math.floorDiv(block.getX(), 16), Math.floorDiv(block.getZ(), 16))) {
            positions.add(new PhysicsPosition(block.getX(), block.getY(), block.getZ()));
        }
    }

    private void flushPistonPositions(java.util.Set<PhysicsPosition> positions, long generation, int retries) {
        var pending = new LinkedHashSet<PhysicsPosition>();
        World world = world();
        for (var pos : positions) {
            if (!pistonDeltaHold.isCurrent(pos, generation)) continue;
            if (!config().ownsBlockStrict(pos.x(), pos.z())
                    || !world.isChunkLoaded(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16))) {
                pistonDeltaHold.release(pos, generation);
                continue;
            }
            var block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block.getType() == Material.MOVING_PISTON && retries < 4) {
                pending.add(pos);
                continue;
            }
            if (!pistonDeltaHold.release(pos, generation)) continue;
            markChunkDirty(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16));
            publishBlockDelta(pos.x(), pos.y(), pos.z(), blockDataKey(block), "paper-piston-settled");
            schedulePhysicsNeighborhood(block);
        }
        if (!pending.isEmpty()) Bukkit.getScheduler().runTaskLater(plugin,
                () -> flushPistonPositions(pending, generation, retries + 1), 1L);
    }

    private void queuePhysicsPosition(int x, int y, int z) {
        if (!config().ownsBlockStrict(x, z) || y < world().getMinHeight() || y >= world().getMaxHeight()) return;
        PhysicsPosition pos = new PhysicsPosition(x, y, z);
        if (!pendingPhysics.contains(pos) && pendingPhysics.size() >= PHYSICS_QUEUE_LIMIT) {
            long now = System.currentTimeMillis();
            if (now - lastPhysicsOverflowMillis >= 10000L) {
                lastPhysicsOverflowMillis = now;
                plugin.getLogger().warning("physics delta queue saturated; excess updates will require chunk refresh");
            }
            return;
        }
        pendingPhysics.add(pos);
        if (!physicsDrainScheduled) {
            physicsDrainScheduled = true;
            Bukkit.getScheduler().runTask(plugin, this::drainPhysics);
        }
    }

    private void drainPhysics() {
        physicsDrainScheduled = false;
        if (!config().liveBlockDeltasEnabled) {
            pendingPhysics.clear();
            return;
        }
        World world = world();
        var iterator = pendingPhysics.iterator();
        int remaining = PHYSICS_TICK_BUDGET;
        while (iterator.hasNext() && remaining-- > 0) {
            PhysicsPosition pos = iterator.next();
            iterator.remove();
            if (!config().ownsBlockStrict(pos.x(), pos.z())
                    || !world.isChunkLoaded(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16))) continue;
            org.bukkit.block.Block current = world.getBlockAt(pos.x(), pos.y(), pos.z());
            String state = blockDataKey(current);
            if (state.equals(recentPublishedStates.get(pos))) continue;
            markChunkDirty(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16));
            publishBlockDelta(pos.x(), pos.y(), pos.z(), state, "paper-native-physics");
        }
        if (!pendingPhysics.isEmpty() && !physicsDrainScheduled) {
            physicsDrainScheduled = true;
            Bukkit.getScheduler().runTask(plugin, this::drainPhysics);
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
                if (y >= world.getMinHeight() && y < world.getMaxHeight()
                        && world.isChunkLoaded(Math.floorDiv(x, 16), Math.floorDiv(z, 16))) {
                    schedulePhysicsNeighborhood(world.getBlockAt(x, y, z));
                }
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
        // A native piston event drives client animation; intermediate corrections would erase it.
        if (pistonDeltaHold.isHeld(new PhysicsPosition(blockX, y, blockZ))) return null;
        // Capture a versioned final state even when asynchronous live push is
        // disabled or temporarily disconnected: a client-predicted door still
        // requires a compact authoritative RPC reply before its ACK.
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
        boolean sent = config.liveBlockDeltasEnabled && transport != null
                && transport.push(MeshNodeEndpoints.BLOCK_DELTA, delta);
        if (sent) recentPublishedStates.put(new PhysicsPosition(blockX, y, blockZ), materialKey);
        else recentPublishedStates.remove(new PhysicsPosition(blockX, y, blockZ));
        if (config.liveBlockDeltasDebug) {
            plugin.getLogger().info("live block delta " + (sent ? "sent" : "dropped") + " "
                    + materialKey + " at " + blockX + "," + y + "," + blockZ + " reason=" + reason);
        }
        return delta;
    }

    public static String blockDataKey(org.bukkit.block.Block block) {
        return block.getBlockData().getAsString(false);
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

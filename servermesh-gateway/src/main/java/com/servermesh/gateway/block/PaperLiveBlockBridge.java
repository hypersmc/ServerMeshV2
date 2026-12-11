package com.servermesh.gateway.block;

import com.servermesh.nodeapi.MeshNodeClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockDelta;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.chunk.ChunkSnapshotApplier;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeEndpoints;

import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.network.packet.server.play.BlockEntityDataPacket;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Applies live shard-originated block deltas to the gateway's client-facing world.
 *
 * This is the first step from "gateway asks Paper for snapshots" toward "Paper pushes live world
 * changes into the mesh". Paper/plugin-originated changes arrive on the persistent transport as
 * a BLOCK_DELTA push; the gateway updates its Minestom instance and sends a direct block update to
 * players watching that area.
 */
public final class PaperLiveBlockBridge {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final ShardHealthMonitor healthMonitor;
    private final InstanceContainer instance;
    private final GatewayDimensionInstances instances;
    private final ObjectMapper mapper;
    private final BlockEntityStore blockEntityStore;
    private volatile MeshNodeClient shardClient;

    /** Door halves must be applied together; otherwise the client can render a split open/closed door. */
    private final Map<DoorKey, DoorGroup> pendingDoorDeltas = new ConcurrentHashMap<>();
    private final BlockVersionFence confirmedBlocks = new BlockVersionFence(65536, 15000L);
    private final Map<String, Long> suppressedDeltaLogTimes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService doorCoalescer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "servermesh-door-delta-coalescer");
        thread.setDaemon(true);
        return thread;
    });

    public PaperLiveBlockBridge(GatewayConfig config,
                         RegionDirectory directory,
                         ShardHealthMonitor healthMonitor,
                         InstanceContainer instance,
                         ObjectMapper mapper,
                         BlockEntityStore blockEntityStore) {
        this(config, directory, healthMonitor, GatewayDimensionInstances.single(instance, config), mapper, blockEntityStore);
    }

    public PaperLiveBlockBridge(GatewayConfig config,
                         RegionDirectory directory,
                         ShardHealthMonitor healthMonitor,
                         GatewayDimensionInstances instances,
                         ObjectMapper mapper,
                         BlockEntityStore blockEntityStore) {
        this.config = config;
        this.directory = directory;
        this.healthMonitor = healthMonitor;
        this.instances = java.util.Objects.requireNonNull(instances, "instances");
        this.instance = this.instances.defaultInstance();
        this.mapper = mapper;
        this.blockEntityStore = blockEntityStore;
    }

    /** Set after Gateway constructs the transport; keeps existing test constructors compatible. */
    public void setShardClient(MeshNodeClient shardClient) {
        this.shardClient = shardClient;
    }

    public void handlePush(String reportingShardId, String operation, JsonNode payload) {
        if (!config.paperLiveBlockBridgeEnabled) {
            return;
        }
        try {
            if (MeshNodeEndpoints.BLOCK_DELTA.equals(operation)) {
                BlockDelta delta = mapper.treeToValue(payload, BlockDelta.class);
                apply(reportingShardId, delta);
                return;
            }
            if (MeshNodeEndpoints.BLOCK_ENTITY_DELTA.equals(operation)) {
                BlockEntityDelta delta = mapper.treeToValue(payload, BlockEntityDelta.class);
                applyBlockEntity(reportingShardId, delta);
            }
        } catch (Exception e) {
            System.err.printf("[gateway] live block/block-entity delta decode failed from %s operation=%s: %s%n",
                    reportingShardId, operation, e.getMessage());
        }
    }

    private void apply(String reportingShardId, BlockDelta delta) {
        if (delta == null) return;
        String payloadShardId = delta.shardId() == null || delta.shardId().isBlank() ? reportingShardId : delta.shardId();
        if (payloadShardId == null || payloadShardId.isBlank()) return;

        String shardId = canonicalShardIdForBlock(reportingShardId, payloadShardId, delta.dimension(), delta.blockX(), delta.blockZ());
        if (shardId == null || shardId.isBlank()) {
            logSuppressed("unknown-block-delta:" + MeshDimension.normalize(delta.dimension()) + ":" + payloadShardId,
                    "[gateway] ignored block delta from unknown shard alias %s at %d,%d,%d dimension=%s%n",
                    payloadShardId, delta.blockX(), delta.y(), delta.blockZ(), MeshDimension.normalize(delta.dimension()));
            return;
        }

        if (isStrictConfiguredShard(payloadShardId, delta.dimension())
                && isStrictConfiguredShard(reportingShardId, delta.dimension())
                && !payloadShardId.equals(reportingShardId)) {
            logSuppressed("spoofed-block-delta:" + reportingShardId + ":" + payloadShardId,
                    "[gateway] ignored spoofed block delta: connection=%s payload=%s at %d,%d,%d%n",
                    reportingShardId, payloadShardId, delta.blockX(), delta.y(), delta.blockZ());
            return;
        }

        Optional<ShardRoute> strictOwner = directory.ownerForBlockIfInBounds(delta.dimension(), delta.blockX(), delta.blockZ());
        if (strictOwner.isPresent() && !strictOwner.get().shardId().equals(shardId)) {
            // Overlap/prewarm chunks are allowed for snapshots, but live block authority should only
            // be applied from the shard that owns the block coordinate. Keep this quiet by default:
            // Paper side plugins can legitimately fire neighbor/physics events in overlap areas.
            if (config.paperLiveBlockBridgeDebug) {
                logSuppressed("foreign-block-delta:" + shardId + ":" + strictOwner.get().shardId(),
                        "[gateway] ignored block delta from %s for %d,%d,%d owned by %s%n",
                        shardId, delta.blockX(), delta.y(), delta.blockZ(), strictOwner.get().shardId());
            }
            return;
        }
        if (strictOwner.isEmpty()) {
            if (config.paperLiveBlockBridgeDebug) {
                logSuppressed("unowned-block-delta:" + shardId + ":" + delta.dimension(),
                        "[gateway] ignored block delta from %s for %d,%d,%d: no strict owner in %s%n",
                        shardId, delta.blockX(), delta.y(), delta.blockZ(), delta.dimension());
            }
            return;
        }

        if (healthMonitor.isUnavailable(shardId)) {
            return;
        }

        BlockDelta canonicalDelta = blockDeltaWithShard(delta, shardId);
        MeshNodeClient client = shardClient;
        if (client != null) {
            client.invalidateChunk(shardId, canonicalDelta.dimension(),
                    Math.floorDiv(canonicalDelta.blockX(), 16),
                    Math.floorDiv(canonicalDelta.blockZ(), 16));
        }
        if (isDoorBlock(canonicalDelta.block())) {
            queueDoorDelta(canonicalDelta);
            return;
        }

        Block block = ChunkSnapshotApplier.block(canonicalDelta.block());
        applyDirect(List.of(new AppliedBlock(canonicalDelta, block)));
    }


    private void applyBlockEntity(String reportingShardId, BlockEntityDelta delta) {
        if (delta == null) return;
        String payloadShardId = delta.shardId() == null || delta.shardId().isBlank() ? reportingShardId : delta.shardId();
        if (payloadShardId == null || payloadShardId.isBlank()) return;

        String shardId = canonicalShardIdForBlock(reportingShardId, payloadShardId, delta.dimension(), delta.blockX(), delta.blockZ());
        if (shardId == null || shardId.isBlank()) {
            logSuppressed("unknown-block-entity-delta:" + MeshDimension.normalize(delta.dimension()) + ":" + payloadShardId,
                    "[gateway] ignored block entity delta from unknown shard alias %s at %d,%d,%d dimension=%s%n",
                    payloadShardId, delta.blockX(), delta.blockY(), delta.blockZ(), MeshDimension.normalize(delta.dimension()));
            return;
        }

        if (isStrictConfiguredShard(payloadShardId, delta.dimension())
                && isStrictConfiguredShard(reportingShardId, delta.dimension())
                && !payloadShardId.equals(reportingShardId)) {
            logSuppressed("spoofed-block-entity-delta:" + reportingShardId + ":" + payloadShardId,
                    "[gateway] ignored spoofed block entity delta: connection=%s payload=%s at %d,%d,%d%n",
                    reportingShardId, payloadShardId, delta.blockX(), delta.blockY(), delta.blockZ());
            return;
        }

        Optional<ShardRoute> strictOwner = directory.ownerForBlockIfInBounds(delta.dimension(), delta.blockX(), delta.blockZ());
        if (strictOwner.isPresent() && !strictOwner.get().shardId().equals(shardId)) {
            if (config.paperLiveBlockBridgeDebug) {
                logSuppressed("foreign-block-entity-delta:" + shardId + ":" + strictOwner.get().shardId(),
                        "[gateway] ignored block entity delta from %s for %d,%d,%d owned by %s%n",
                        shardId, delta.blockX(), delta.blockY(), delta.blockZ(), strictOwner.get().shardId());
            }
            return;
        }
        if (strictOwner.isEmpty()) {
            if (config.paperLiveBlockBridgeDebug) {
                logSuppressed("unowned-block-entity-delta:" + shardId + ":" + delta.dimension(),
                        "[gateway] ignored block entity delta from %s for %d,%d,%d: no strict owner in %s%n",
                        shardId, delta.blockX(), delta.blockY(), delta.blockZ(), delta.dimension());
            }
            return;
        }

        if (healthMonitor.isUnavailable(shardId)) {
            return;
        }

        BlockEntityDelta canonicalDelta = blockEntityDeltaWithShard(delta, shardId);
        if (canonicalDelta.isRemove()) {
            blockEntityStore.remove(canonicalDelta.dimension(), canonicalDelta.blockX(), canonicalDelta.blockY(), canonicalDelta.blockZ());
            return;
        }

        BlockEntitySnapshot snapshot = canonicalDelta.snapshot();
        if (snapshot == null) {
            return;
        }
        boolean applied = blockEntityStore.upsert(snapshot);
        if (applied && snapshot.hasSignTextData()) {
            MeshNodeClient client = shardClient;
            if (client != null) client.invalidateChunk(shardId, snapshot.dimension(),
                    Math.floorDiv(snapshot.blockX(), 16), Math.floorDiv(snapshot.blockZ(), 16));
            applySignSnapshot(snapshot);
        }
    }

    private void applySignSnapshot(BlockEntitySnapshot snapshot) {
        instances.instance(snapshot.dimension()).scheduleNextTick(inst -> {
            if (healthMonitor.isUnavailable(snapshot.shardId())
                    || !snapshot.equals(blockEntityStore.get(snapshot.dimension(), snapshot.blockX(), snapshot.blockY(), snapshot.blockZ()))) return;
            var chunk = inst.getChunk(Math.floorDiv(snapshot.blockX(), 16), Math.floorDiv(snapshot.blockZ(), 16));
            if (chunk == null || !chunk.isLoaded()) return;
            Block current = inst.getBlock(snapshot.blockX(), snapshot.blockY(), snapshot.blockZ(), Condition.NONE);
            if (!current.key().asString().equals(snapshot.type())) return;
            Block updated = ChunkSnapshotApplier.block(current.state(), snapshot);
            inst.setBlock(snapshot.blockX(), snapshot.blockY(), snapshot.blockZ(), updated);
            BlockDelta synthetic = new BlockDelta(
                    snapshot.shardId(),
                    snapshot.dimension(),
                    snapshot.updatedAtMillis(),
                    snapshot.blockX(),
                    snapshot.blockY(),
                    snapshot.blockZ(),
                    updated.state(),
                    "block-entity-sign",
                    snapshot.updatedAtMillis()
            );
            sendDirectBlockUpdate(synthetic, updated);
        });
    }
    private String canonicalShardIdForBlock(String reportingShardId, String payloadShardId, String dimension, int blockX, int blockZ) {
        String normalizedDimension = MeshDimension.normalize(dimension);
        if (payloadShardId != null && directory.byId(normalizedDimension, payloadShardId).isPresent()) {
            return payloadShardId;
        }
        if (reportingShardId != null && directory.byId(normalizedDimension, reportingShardId).isPresent()) {
            return reportingShardId;
        }
        Optional<ShardRoute> strictOwner = directory.ownerForBlockIfInBounds(normalizedDimension, blockX, blockZ);
        if (strictOwner.isPresent()) {
            return strictOwner.get().shardId();
        }
        return null;
    }

    private boolean isStrictConfiguredShard(String shardId, String dimension) {
        return shardId != null && directory.byId(MeshDimension.normalize(dimension), shardId).isPresent();
    }

    private BlockDelta blockDeltaWithShard(BlockDelta delta, String shardId) {
        if (delta == null || shardId == null || shardId.isBlank() || shardId.equals(delta.shardId())) {
            return delta;
        }
        return new BlockDelta(
                shardId,
                delta.dimension(),
                delta.sequence(),
                delta.blockX(),
                delta.y(),
                delta.blockZ(),
                delta.block(),
                delta.reason(),
                delta.createdAtMillis()
        );
    }

    private BlockEntityDelta blockEntityDeltaWithShard(BlockEntityDelta delta, String shardId) {
        if (delta == null || shardId == null || shardId.isBlank() || shardId.equals(delta.shardId())) {
            return delta;
        }
        BlockEntitySnapshot snapshot = blockEntitySnapshotWithShard(delta.snapshot(), shardId);
        return new BlockEntityDelta(
                shardId,
                delta.dimension(),
                delta.sequence(),
                delta.action(),
                delta.blockX(),
                delta.blockY(),
                delta.blockZ(),
                snapshot,
                delta.reason(),
                delta.createdAtMillis()
        );
    }

    private BlockEntitySnapshot blockEntitySnapshotWithShard(BlockEntitySnapshot snapshot, String shardId) {
        if (snapshot == null || shardId == null || shardId.isBlank() || shardId.equals(snapshot.shardId())) {
            return snapshot;
        }
        return new BlockEntitySnapshot(
                shardId,
                snapshot.dimension(),
                snapshot.blockX(),
                snapshot.blockY(),
                snapshot.blockZ(),
                snapshot.type(),
                snapshot.signLines(),
                snapshot.textColor(),
                snapshot.glowingText(),
                snapshot.customName(),
                snapshot.inventorySize(),
                snapshot.items(),
                snapshot.updatedAtMillis(),
                snapshot.revision(),
                snapshot.guiState()
        );
    }

    private void logSuppressed(String key, String format, Object... args) {
        long now = System.currentTimeMillis();
        long interval = 5000L;
        Long previous = suppressedDeltaLogTimes.put(key, now);
        if (previous == null || now - previous >= interval) {
            System.err.printf(format, args);
        }
    }


    /**
     * Resolve a client's predicted door toggle using the actual final Paper
     * states. Update both halves and send the resulting block changes BEFORE
     * acknowledging that particular client prediction sequence.
     *
     * Called on the async RPC completion thread. The world update and ACK
     * execute together on the next Minestom instance tick.
     */
    public boolean reconcileDoorInteraction(String shardId, String dimension,
                                            int x, int lowerY, int z,
                                            List<BlockDelta> authoritative,
                                            Player player, Runnable acknowledgeAfterBlocks) {
        Optional<List<BlockDelta>> verified = DoorDeltaReconciler.validate(
                shardId, dimension, x, lowerY, z, authoritative);
        return verified.isPresent() && reconcileMutation(shardId, dimension, x, lowerY, z,
                verified.get(), player, acknowledgeAfterBlocks);
    }

    /** All local predicted mutations share the same bounded authority and ACK path. */
    public boolean reconcileMutation(String shardId, String dimension, int x, int y, int z,
                                     List<BlockDelta> authoritative, Player player, Runnable acknowledgeAfterBlocks) {
        Optional<List<BlockDelta>> verified = MutationDeltaReconciler.validate(shardId, dimension, x, y, z, authoritative);
        if (verified.isEmpty()) return false;
        List<AppliedBlock> states = new ArrayList<>();
        for (BlockDelta delta : verified.get()) {
            Optional<ShardRoute> owner = directory.ownerForBlockIfInBounds(dimension, delta.blockX(), delta.blockZ());
            if (owner.isEmpty() || !shardId.equals(owner.get().shardId())) return false;
            Block block = ChunkSnapshotApplier.block(delta.block());
            int propertyStart = delta.block().indexOf('[');
            String key = propertyStart < 0 ? delta.block() : delta.block().substring(0, propertyStart);
            if (!block.key().asString().equals(key)) return false;
            // Do not ACK a material-only fallback when the reply contains
            // explicit facing/hinge/half/etc. properties that failed to decode.
            if (propertyStart >= 0) {
                if (!delta.block().endsWith("]")) return false;
                for (String property : delta.block().substring(propertyStart + 1, delta.block().length() - 1).split(",")) {
                    String[] pair = property.split("=", 2);
                    if (pair.length != 2 || !pair[1].equals(block.getProperty(pair[0]))) return false;
                }
            }
            states.add(new AppliedBlock(delta, block));
        }
        MeshNodeClient client = shardClient;
        if (client != null) {
            for (AppliedBlock state : states) {
                BlockDelta delta = state.delta();
                client.invalidateChunk(shardId, dimension, Math.floorDiv(delta.blockX(), 16),
                        Math.floorDiv(delta.blockZ(), 16));
            }
        }
        instances.instance(dimension).scheduleNextTick(inst -> {
            try {
                List<AppliedBlock> accepted = new ArrayList<>();
                if (!healthMonitor.isUnavailable(shardId)) {
                    for (AppliedBlock state : states) {
                        BlockDelta delta = state.delta();
                        if (!confirmedBlocks.accept(delta)) continue;
                        Block block = withCachedSign(delta, state.block());
                        ((InstanceContainer) inst).setBlock(delta.blockX(), delta.y(), delta.blockZ(), block, false);
                        accepted.add(new AppliedBlock(delta, block));
                    }
                    for (AppliedBlock state : accepted) sendDirectBlockUpdate(state.delta(), state.block());
                }
            } finally {
                // A newer live push may already have won. Resend the actual
                // current state to the initiator even when the response was stale.
                if (player != null && player.isOnline()) {
                    try {
                        if (instances.instance(dimension).getPlayers().contains(player)) {
                            for (AppliedBlock state : states) {
                                BlockDelta delta = state.delta();
                                Block current = inst.getBlock(delta.blockX(), delta.y(), delta.blockZ(), Condition.NONE);
                                player.sendPacket(new BlockChangePacket(new BlockVec(delta.blockX(), delta.y(), delta.blockZ()), current));
                            }
                        }
                    } finally {
                        if (acknowledgeAfterBlocks != null) acknowledgeAfterBlocks.run();
                    }
                }
            }
        });
        return true;
    }

    private void queueDoorDelta(BlockDelta delta) {
        if (confirmedBlocks.isStale(delta)) return;
        DoorKey key = DoorKey.from(delta);
        DoorGroup group = pendingDoorDeltas.computeIfAbsent(key, ignored -> new DoorGroup());
        synchronized (group) {
            if (isUpperDoorHalf(delta.block())) {
                if (group.upper == null || BlockVersionFence.newer(delta, group.upper)) group.upper = delta;
            } else {
                if (group.lower == null || BlockVersionFence.newer(delta, group.lower)) group.lower = delta;
            }
            if (!group.scheduled) {
                group.scheduled = true;
                long delay = Math.max(20L, config.paperDoorDeltaCoalesceMillis);
                doorCoalescer.schedule(() -> flushDoorGroup(key), delay, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void flushDoorGroup(DoorKey key) {
        DoorGroup group = pendingDoorDeltas.remove(key);
        if (group == null) {
            return;
        }
        List<AppliedBlock> blocks = new ArrayList<>(2);
        synchronized (group) {
            // Apply upper first, lower last. Both are still applied during the same gateway tick.
            if (group.upper != null) {
                blocks.add(new AppliedBlock(group.upper, ChunkSnapshotApplier.block(group.upper.block())));
            }
            if (group.lower != null) {
                blocks.add(new AppliedBlock(group.lower, ChunkSnapshotApplier.block(group.lower.block())));
            }
        }
        if (!blocks.isEmpty()) {
            applyDirect(blocks);
        }
    }

    private void applyDirect(List<AppliedBlock> appliedBlocks) {
        if (appliedBlocks == null || appliedBlocks.isEmpty()) {
            return;
        }
        instances.instance(appliedBlocks.getFirst().delta().dimension()).scheduleNextTick(inst -> {
            List<AppliedBlock> safeBlocks = appliedBlocks.stream()
                    .filter(applied -> !healthMonitor.isUnavailable(applied.delta().shardId()))
                    .filter(applied -> confirmedBlocks.accept(applied.delta())).toList();
            List<AppliedBlock> resolved = new ArrayList<>(safeBlocks.size());
            for (AppliedBlock applied : safeBlocks) {
                BlockDelta delta = applied.delta();
                Block block = withCachedSign(delta, applied.block());
                ((InstanceContainer) inst).setBlock(delta.blockX(), delta.y(), delta.blockZ(), block, false);
                resolved.add(new AppliedBlock(delta, block));
            }
            for (AppliedBlock applied : resolved) {
                sendDirectBlockUpdate(applied.delta(), applied.block());
            }
        });
    }

    private Block withCachedSign(BlockDelta delta, Block block) {
        if (!block.key().asString().endsWith("_sign")) return block;
        BlockEntitySnapshot snapshot = blockEntityStore.get(delta.dimension(), delta.blockX(), delta.y(), delta.blockZ());
        if (snapshot == null || !delta.shardId().equals(snapshot.shardId())) return block;
        return ChunkSnapshotApplier.block(block.state(), snapshot);
    }

    private void sendDirectBlockUpdate(BlockDelta delta, Block block) {
        int chunkX = Math.floorDiv(delta.blockX(), 16);
        int chunkZ = Math.floorDiv(delta.blockZ(), 16);
        BlockChangePacket packet = new BlockChangePacket(new BlockVec(delta.blockX(), delta.y(), delta.blockZ()), block);
        BlockEntityDataPacket signPacket = block.key().asString().endsWith("_sign") && block.nbt() != null
                ? new BlockEntityDataPacket(new BlockVec(delta.blockX(), delta.y(), delta.blockZ()),
                        block.registry().blockEntityId(), block.nbt()) : null;
        int radiusChunks = Math.max(1, config.streamRadiusChunks + 1);
        int sent = 0;
        for (Player player : instances.instance(delta.dimension()).getPlayers()) {
            int playerChunkX = player.getPosition().chunkX();
            int playerChunkZ = player.getPosition().chunkZ();
            if (Math.abs(playerChunkX - chunkX) > radiusChunks || Math.abs(playerChunkZ - chunkZ) > radiusChunks) {
                continue;
            }
            player.sendPacket(packet);
            if (signPacket != null) player.sendPacket(signPacket);
            sent++;
        }
        if (config.paperLiveBlockBridgeDebug) {
            System.out.printf("[gateway] live block delta applied %s at %d,%d,%d reason=%s viewers=%d%n",
                    delta.block(), delta.blockX(), delta.y(), delta.blockZ(), delta.reason(), sent);
        }
    }

    private static boolean isDoorBlock(String block) {
        return block != null && block.contains("_door");
    }

    private static boolean isUpperDoorHalf(String block) {
        if (block == null) return false;
        String lower = block.toLowerCase();
        return lower.contains("half=upper") || lower.contains("half=top");
    }

    private record AppliedBlock(BlockDelta delta, Block block) {}

    private static final class DoorGroup {
        private BlockDelta lower;
        private BlockDelta upper;
        private boolean scheduled;
    }

    private record DoorKey(String shardId, String dimension, int x, int lowerY, int z) {
        public static DoorKey from(BlockDelta delta) {
            int lowerY = isUpperDoorHalf(delta.block()) ? delta.y() - 1 : delta.y();
            return new DoorKey(Objects.requireNonNullElse(delta.shardId(), ""), delta.dimension(), delta.blockX(), lowerY, delta.blockZ());
        }
    }
}
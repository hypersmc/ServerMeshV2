package com.servermesh.gateway.block;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.MeshDimension;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Gateway-side cache for shard-authoritative block entity metadata.
 *
 * Dimension is included in keys so a container at x/y/z in Nether can never reuse
 * an overworld container session/snapshot.
 */
public final class BlockEntityStore {
    private final Map<String, BlockEntitySnapshot> snapshots = new ConcurrentHashMap<>();
    private final List<Consumer<BlockEntitySnapshot>> upsertListeners = new CopyOnWriteArrayList<>();

    public void addUpsertListener(Consumer<BlockEntitySnapshot> listener) {
        if (listener != null) {
            upsertListeners.add(listener);
        }
    }

    public void applySnapshot(ChunkSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        for (BlockEntitySnapshot blockEntity : snapshot.blockEntities()) {
            upsert(blockEntity);
        }
    }

    public boolean upsert(BlockEntitySnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        String key = positionKey(snapshot.dimension(), snapshot.blockX(), snapshot.blockY(), snapshot.blockZ());
        final boolean[] applied = {false};
        snapshots.compute(key, (ignored, existing) -> {
            if (existing != null && compareFreshness(existing, snapshot) > 0) {
                return existing;
            }
            applied[0] = true;
            return snapshot;
        });
        if (applied[0]) {
            notifyUpsert(snapshot);
        }
        return applied[0];
    }

    public void remove(int blockX, int blockY, int blockZ) {
        remove(MeshDimension.OVERWORLD, blockX, blockY, blockZ);
    }

    public void remove(String dimension, int blockX, int blockY, int blockZ) {
        snapshots.remove(positionKey(dimension, blockX, blockY, blockZ));
    }

    public void removeShard(String shardId) {
        if (shardId == null || shardId.isBlank()) {
            return;
        }
        snapshots.entrySet().removeIf(entry -> shardId.equals(entry.getValue().shardId()));
    }

    public BlockEntitySnapshot get(int blockX, int blockY, int blockZ) {
        return get(MeshDimension.OVERWORLD, blockX, blockY, blockZ);
    }

    public BlockEntitySnapshot get(String dimension, int blockX, int blockY, int blockZ) {
        return snapshots.get(positionKey(dimension, blockX, blockY, blockZ));
    }

    public int size() {
        return snapshots.size();
    }

    public static String positionKey(String dimension, int x, int y, int z) {
        return MeshDimension.normalize(dimension) + ":" + positionKey(x, y, z);
    }

    public static long positionKey(int x, int y, int z) {
        long key = ((long) x & 0x3FFFFFFL) << 38;
        key |= ((long) z & 0x3FFFFFFL) << 12;
        key |= (long) y & 0xFFFL;
        return key;
    }

    private void notifyUpsert(BlockEntitySnapshot snapshot) {
        for (Consumer<BlockEntitySnapshot> listener : upsertListeners) {
            try {
                listener.accept(snapshot);
            } catch (Exception e) {
                System.err.printf("[gateway] block entity listener failed at %s %d,%d,%d: %s%n",
                        snapshot.dimension(), snapshot.blockX(), snapshot.blockY(), snapshot.blockZ(), e.getMessage());
            }
        }
    }

    private static int compareFreshness(BlockEntitySnapshot left, BlockEntitySnapshot right) {
        boolean leftHasRevision = left.revision() > 0L;
        boolean rightHasRevision = right.revision() > 0L;
        if (leftHasRevision && rightHasRevision) {
            int byRevision = Long.compare(left.revision(), right.revision());
            if (byRevision != 0) {
                return byRevision;
            }
        } else if (leftHasRevision != rightHasRevision) {
            return leftHasRevision ? 1 : -1;
        }
        return Long.compare(left.updatedAtMillis(), right.updatedAtMillis());
    }
}

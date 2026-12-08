package com.servermesh.gateway.block;

import com.servermesh.common.world.BlockDelta;
import java.util.LinkedHashMap;

/** Bounded, short-lived per-coordinate protection against reordered push/RPC deltas. */
final class BlockVersionFence {
    private record Key(String shard, String dimension, int x, int y, int z) {
        static Key of(BlockDelta d) { return new Key(d.shardId(), d.dimension(), d.blockX(), d.y(), d.blockZ()); }
    }
    private record Seen(BlockDelta delta, long expiresAt) {}
    private final int limit;
    private final long ttl;
    private final LinkedHashMap<Key, Seen> versions = new LinkedHashMap<>(16, .75f, true);

    BlockVersionFence(int limit, long ttl) { this.limit = limit; this.ttl = ttl; }

    static boolean newer(BlockDelta candidate, BlockDelta previous) {
        // Paper assigns sequence and timestamp together on its world thread.
        // Timestamp also lets a fresh process with a reset sequence make progress.
        int time = Long.compare(candidate.createdAtMillis(), previous.createdAtMillis());
        return time > 0 || (time == 0 && candidate.sequence() > previous.sequence());
    }

    synchronized boolean isStale(BlockDelta delta) {
        Seen seen = versions.get(Key.of(delta));
        return seen != null && seen.expiresAt() >= System.currentTimeMillis() && !newer(delta, seen.delta());
    }

    synchronized boolean accept(BlockDelta delta) {
        if (isStale(delta)) return false;
        versions.put(Key.of(delta), new Seen(delta, System.currentTimeMillis() + ttl));
        while (versions.size() > limit) versions.remove(versions.keySet().iterator().next());
        return true;
    }
}

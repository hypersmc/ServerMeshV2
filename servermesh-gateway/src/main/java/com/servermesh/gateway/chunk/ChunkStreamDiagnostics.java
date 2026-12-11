package com.servermesh.gateway.chunk;

import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.common.diagnostics.ChunkPipelineTimings;

import net.minestom.server.ServerFlag;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Optional, bounded diagnostics for determining which player window surrounds
 * a generated chunk. Minestom independently requests chunks from its player
 * view-distance and setInstance/teleport flows; those calls have no direct
 * player-origin argument by the time Generator#generate runs.
 *
 * Proximity is therefore a CORRELATION, not a claim of exact causality.
 * Never use these data to alter world state or choose shard ownership.
 */
public final class ChunkStreamDiagnostics implements AutoCloseable {
    private static final long REPORT_INTERVAL_MILLIS = 5000L;
    private static final long PLAYER_TRACE_TTL_MILLIS = 30000L;

    private final boolean enabled;
    private final int streamRadius;
    private final int prewarmRadius;
    private final Map<UUID, PlayerTrace> players = new ConcurrentHashMap<>();
    private final Map<String, ShardCounters> counters = new ConcurrentHashMap<>();
    private final Map<String, ChunkPipelineTimings> generationTimings = new ConcurrentHashMap<>();
    private final ScheduledExecutorService reporter;

    public ChunkStreamDiagnostics(GatewayConfig config) {
        this.enabled = config.chunkStreamDiagnosticsEnabled;
        this.streamRadius = Math.max(1, config.streamRadiusChunks);
        this.prewarmRadius = Math.max(1, config.prewarmRadiusChunks);
        this.reporter = enabled ? Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "servermesh-chunkdiag-reporter");
            thread.setDaemon(true);
            return thread;
        }) : null;
        if (enabled) {
            reporter.scheduleAtFixedRate(() -> {
                try {
                    counters.forEach((shard, stats) -> reportIfDue(shard, stats, false));
                } catch (RuntimeException e) {
                    System.err.println("[gateway] chunkdiag summary failed: " + e.getMessage());
                }
            }, 5, 5, TimeUnit.SECONDS);
            System.out.printf("[gateway] chunkdiag enabled minestomServerViewRadius=%d"
                            + " streamRadius=%d prewarmRadius=%d"
                            + " (proximity is correlation, not exact request origin)%n",
                    ServerFlag.CHUNK_VIEW_DISTANCE, streamRadius, prewarmRadius);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    /** Record the requested location while Minestom is still in configuration. */
    public void observe(Player player, String dimension, Pos target, String reason) {
        if (!enabled || player == null || target == null) return;
        int clientView = player.getSettings().viewDistance();
        record(player.getUuid(), player.getUsername(), dimension, target, reason, clientView);
    }

    /** Record a newly requested explicit interest window, not every movement packet. */
    public void window(UUID playerId, String dimension, Pos target, String reason) {
        if (!enabled || playerId == null || target == null) return;
        PlayerTrace previous = players.get(playerId);
        String name = previous == null ? playerId.toString() : previous.name();
        int clientView = previous == null ? -1 : previous.clientView();
        record(playerId, name, dimension, target, "explicit-window:" + reason, clientView);
    }

    public void prewarm(UUID playerId, String dimension, String shard, Pos position) {
        if (!enabled) return;
        System.out.printf("[gateway] chunkdiag prewarm player=%s shard=%s dimension=%s"
                        + " centerChunk=%d,%d radius=%d via=node-prewarm (not native chunk request)%n",
                displayName(playerId), shard, dimension,
                position.chunkX(), position.chunkZ(), prewarmRadius);
    }

    public void playerLeft(UUID playerId) {
        if (enabled && playerId != null) players.remove(playerId);
    }

    private void record(UUID id, String name, String dimension, Pos target,
                        String reason, int clientView) {
        int effectiveView = clientView < 0 ? -1 : Math.min(clientView, ServerFlag.CHUNK_VIEW_DISTANCE);
        long now = System.currentTimeMillis();
        PlayerTrace next = new PlayerTrace(name, dimension, target.chunkX(), target.chunkZ(),
                reason, clientView, now);
        PlayerTrace old = players.put(id, next);
        // Avoid logging each callback in the same chunk unless its cause changed.
        if (old != null && old.chunkX() == next.chunkX() && old.chunkZ() == next.chunkZ()
                && old.dimension().equals(dimension) && old.reason().equals(reason)) return;
        int travel = old == null ? 0 : chunkRadius(old.chunkX(), old.chunkZ(), next.chunkX(), next.chunkZ());
        System.out.printf("[gateway] chunkdiag position player=%s event=%s dimension=%s"
                        + " targetChunk=%d,%d targetBlock=%.2f,%.2f,%.2f"
                        + " jumpChunks=%d clientViewRadius=%d effectiveViewRadius=%d"
                        + " minestomServerViewRadius=%d streamRadius=%d%n",
                name, reason, dimension, target.chunkX(), target.chunkZ(),
                target.x(), target.y(), target.z(), travel, clientView,
                effectiveView, ServerFlag.CHUNK_VIEW_DISTANCE, streamRadius);
    }

    private String displayName(UUID id) {
        PlayerTrace trace = players.get(id);
        return trace == null ? String.valueOf(id) : trace.name();
    }

    /** Called from the generator only for chunks which resolve to a shard owner. */
    public void requested(String dimension, String shardId, int chunkX, int chunkZ) {
        if (!enabled) return;
        ShardCounters stats = counters.computeIfAbsent(shardId, ignored -> new ShardCounters());
        stats.requests.increment();
        PlayerTrace nearest = null;
        int distance = Integer.MAX_VALUE;
        long now = System.currentTimeMillis();
        for (PlayerTrace candidate : players.values()) {
            if (!dimension.equals(candidate.dimension())
                    || now - candidate.whenMillis() > PLAYER_TRACE_TTL_MILLIS) continue;
            int radius = chunkRadius(chunkX, chunkZ, candidate.chunkX(), candidate.chunkZ());
            if (radius < distance) {
                distance = radius;
                nearest = candidate;
            }
        }
        if (nearest == null) {
            stats.unattributed.increment();
        } else {
            if (distance <= streamRadius) stats.insideStreamWindow.increment();
            else stats.outsideStreamWindow.increment();
            int previousMaximum = stats.maxDistance.getAndAccumulate(distance, Math::max);
            // Only materialize a sample when we observe a new farthest chunk.
            // Avoid formatting a string for every chunk on the hot generator path.
            if (distance > streamRadius && distance > previousMaximum) {
                stats.outsideSample = chunkX + "," + chunkZ + " around=" + nearest.name()
                        + "@" + nearest.chunkX() + "," + nearest.chunkZ()
                        + " phase=" + nearest.reason() + " distance=" + distance;
            }
        }
        reportIfDue(shardId, stats, false);
    }

    /** Stage durations for successful gateway chunk generation, per owning shard. */
    public void generationTiming(String shardId, long fetchNanos,
                                 long entityStoreNanos, long applyNanos, long totalNanos) {
        if (!enabled) return;
        generationTimings.computeIfAbsent(shardId, id ->
                        new ChunkPipelineTimings(true, "gateway-generation", id,
                                System.out::println, "FetchWall", "BlockEntityStore",
                                "ApplyBlocksBiomes", "Total"))
                .record(fetchNanos, entityStoreNanos, applyNanos, totalNanos);
    }

    public void completed(String shardId) {
        if (!enabled) return;
        ShardCounters stats = counters.computeIfAbsent(shardId, ignored -> new ShardCounters());
        stats.successes.increment();
        reportIfDue(shardId, stats, false);
    }

    public void failed(String shardId, String message) {
        if (!enabled) return;
        ShardCounters stats = counters.computeIfAbsent(shardId, ignored -> new ShardCounters());
        if (message != null && message.contains("native chunk pending request limit reached")) {
            stats.pendingLimit.increment();
        } else {
            stats.otherFailures.increment();
        }
        reportIfDue(shardId, stats, false);
    }

    private static void reportIfDue(String shard, ShardCounters stats, boolean force) {
        if (stats.requests.sum() == 0 && stats.successes.sum() == 0
                && stats.pendingLimit.sum() == 0 && stats.otherFailures.sum() == 0) return;
        long now = System.currentTimeMillis();
        long last = stats.lastReportMillis.get();
        if ((!force && now - last < REPORT_INTERVAL_MILLIS)
                || !stats.lastReportMillis.compareAndSet(last, now)) return;
        System.out.printf("[gateway] chunkdiag summary shard=%s intervalMs=%d"
                        + " requested=%d completed=%d pendingLimit=%d otherFailed=%d"
                        + " nearTrackedWindow=%d outsideTrackedWindow=%d noRecentPlayer=%d"
                        + " maxDistanceChunks=%d outsideSample=%s%n",
                shard, now - last,
                stats.requests.sumThenReset(), stats.successes.sumThenReset(),
                stats.pendingLimit.sumThenReset(), stats.otherFailures.sumThenReset(),
                stats.insideStreamWindow.sumThenReset(), stats.outsideStreamWindow.sumThenReset(),
                stats.unattributed.sumThenReset(), stats.maxDistance.getAndSet(0),
                stats.outsideSample);
        stats.outsideSample = "-";
    }

    @Override
    public void close() {
        if (reporter != null) {
            reporter.shutdownNow();
            counters.forEach((shard, stats) -> reportIfDue(shard, stats, true));
        }
        players.clear();
        counters.clear();
        generationTimings.clear();
    }

    /** Chebyshev radius matches square Minecraft chunk view distance. */
    public static int chunkRadius(int x, int z, int centerX, int centerZ) {
        return Math.max(Math.abs(x - centerX), Math.abs(z - centerZ));
    }

    private record PlayerTrace(String name, String dimension, int chunkX, int chunkZ,
                               String reason, int clientView, long whenMillis) {}

    private static final class ShardCounters {
        final AtomicLong lastReportMillis = new AtomicLong(System.currentTimeMillis());
        final LongAdder requests = new LongAdder();
        final LongAdder successes = new LongAdder();
        final LongAdder pendingLimit = new LongAdder();
        final LongAdder otherFailures = new LongAdder();
        final LongAdder insideStreamWindow = new LongAdder();
        final LongAdder outsideStreamWindow = new LongAdder();
        final LongAdder unattributed = new LongAdder();
        final AtomicInteger maxDistance = new AtomicInteger();
        volatile String outsideSample = "-";
    }
}

package com.servermesh.common.diagnostics;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Optional, bounded per-stage wall-clock timing. Each row is one successful
 * chunk operation, not a tick or an end-to-end player login. Measures may
 * overlap across concurrent requests: never sum averages as elapsed time.
 */
public final class ChunkPipelineTimings {
    private static final int LOG_EVERY = 128;
    private final boolean enabled;
    private final String label;
    private final String shardId;
    private final String[] stageNames;
    private final long[] totals;
    private final Consumer<String> log;
    private long count;

    public ChunkPipelineTimings(boolean enabled, String label, String shardId,
                                Consumer<String> log, String... stageNames) {
        this.enabled = enabled;
        this.label = Objects.requireNonNull(label);
        this.shardId = Objects.requireNonNull(shardId);
        this.log = Objects.requireNonNull(log);
        this.stageNames = stageNames.clone();
        if (this.stageNames.length == 0) throw new IllegalArgumentException("No timing stages");
        this.totals = new long[this.stageNames.length];
    }

    public boolean enabled() {
        return enabled;
    }

    /** Do not call unless every stage succeeded. Cumulative averages since start. */
    public synchronized long record(long... stageNanos) {
        if (!enabled) return 0L;
        if (stageNanos.length != totals.length) {
            throw new IllegalArgumentException("Expected " + totals.length + " stages; got " + stageNanos.length);
        }
        for (int i = 0; i < totals.length; i++) {
            if (stageNanos[i] < 0) throw new IllegalArgumentException("Negative stage duration");
            totals[i] += stageNanos[i];
        }
        count++;
        if (count % LOG_EVERY == 0) {
            StringBuilder summary = new StringBuilder(160)
                    .append("chunkstage layer=").append(label)
                    .append(" shard=").append(shardId)
                    .append(" count=").append(count);
            for (int i = 0; i < totals.length; i++) {
                summary.append(" avg").append(stageNames[i]).append("Ms=")
                        .append(String.format(Locale.ROOT, "%.2f",
                                totals[i] / (double) count / 1_000_000D));
            }
            log.accept(summary.toString());
        }
        return count;
    }
}

package com.servermesh.gateway.chunk;

import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

/**
 * Bounded first-load retries BEFORE Minestom can cache an incomplete chunk.
 * The generator is invoked on a Minestom load virtual thread, not the tick.
 * No retries for identity, auth, ownership or permanent validation failures.
 */
public final class ChunkFetchRetry {
    public static final int MAX_ATTEMPTS = 3;
    private static final long[] BACKOFF_MILLIS = {100L, 250L};

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public record Result<T>(T value, int attempts) { }

    private ChunkFetchRetry() { }

    public static <T> Result<T> fetch(Callable<T> action,
                                      BooleanSupplier ownerAvailable) throws Exception {
        return fetch(action, ownerAvailable, Thread::sleep);
    }

    static <T> Result<T> fetch(Callable<T> action, BooleanSupplier ownerAvailable,
                               Sleeper sleeper) throws Exception {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return new Result<>(action.call(), attempt);
            } catch (Exception failure) {
                if (attempt >= MAX_ATTEMPTS || !retryable(failure)
                        || !ownerAvailable.getAsBoolean()) {
                    throw failure;
                }
                sleeper.sleep(BACKOFF_MILLIS[attempt - 1]);
            }
        }
        throw new IllegalStateException("Unreachable retry state");
    }

    /** Strict allowlist: a changed protocol or mismatched shard must fail closed. */
    static boolean retryable(Exception failure) {
        if (failure instanceof InterruptedException) return false;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("outside shard bounds")
                    || message.contains("identity mismatch")
                    || message.contains("authentication failed")
                    || message.contains("authentication rejected")
                    || message.contains("unsupported native chunk version")
                    || message.contains("invalid chunk")
                    || message.contains("protocol mismatch")) {
                return false;
            }
        }
        cause = failure;
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("native chunk pending request limit reached")
                    || message.contains("native chunk pipeline capacity exhausted")
                    || message.contains("native chunk request timed out")
                    || message.contains("native chunk connection not ready")
                    || message.contains("native chunk session replaced")
                    || message.contains("native chunk channel disconnected")
                    || message.contains("gateway closed the native chunk stream")
                    || message.contains("connection reset")
                    || message.contains("broken pipe")
                    || message.contains("read timed out")) {
                return true;
            }
        }
        return false;
    }
}

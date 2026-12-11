package com.servermesh.gateway.chunk;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ChunkFetchRetryTest {
    @Test
    void transientCapacityErrorRecoversBeforeGeneratorCouldReturn() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        List<Long> delays = new ArrayList<>();
        ChunkFetchRetry.Result<String> result = ChunkFetchRetry.fetch(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("Paper native chunk error: native chunk pipeline capacity exhausted");
            }
            return "authoritative-terrain";
        }, () -> true, delays::add);
        assertEquals("authoritative-terrain", result.value());
        assertEquals(3, result.attempts());
        assertEquals(List.of(100L, 250L), delays);
    }

    @Test
    void singleTransientErrorRecoversOnSecondAttempt() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ChunkFetchRetry.Result<Integer> result = ChunkFetchRetry.fetch(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new IOException("native chunk pending request limit reached");
            }
            return 42;
        }, () -> true, millis -> {});
        assertEquals(42, result.value());
        assertEquals(2, result.attempts());
    }

    @Test
    void exhaustiveFailureHasExactlyThreeAttemptsAndNoInfiniteRetry() {
        AtomicInteger calls = new AtomicInteger();
        Exception error = assertThrows(IOException.class, () -> ChunkFetchRetry.fetch(() -> {
            calls.incrementAndGet();
            throw new IOException("native chunk request timed out at 5,-7");
        }, () -> true, millis -> {}));
        assertTrue(error.getMessage().contains("timed out"));
        assertEquals(3, calls.get());
    }

    @Test
    void neverRetriesCorruptIdentityOrAuthenticationOrOwnership() {
        for (String permanent : List.of("native chunk identity mismatch",
                "chunk is outside shard bounds", "authentication rejected",
                "unsupported native chunk version", "invalid chunk payload size")) {
            AtomicInteger calls = new AtomicInteger();
            assertThrows(IOException.class, () -> ChunkFetchRetry.fetch(() -> {
                calls.incrementAndGet();
                throw new IOException("Paper native chunk error: native chunk pipeline capacity exhausted: " + permanent);
            }, () -> true, millis -> {}));
            assertEquals(1, calls.get(), permanent);
        }
    }

    @Test
    void shardUnavailableCancelsFurtherAttempts() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IOException.class, () -> ChunkFetchRetry.fetch(() -> {
            calls.incrementAndGet();
            throw new IOException("native chunk request timed out at 4,3");
        }, () -> false, millis -> fail("No sleep on offline shard")));
        assertEquals(1, calls.get());
    }

    @Test
    void unknownBukkitErrorFailsClosedWithoutRetry() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> ChunkFetchRetry.fetch(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("Corrupt block palette");
        }, () -> true, millis -> fail("No retry of non-transient errors")));
        assertEquals(1, calls.get());
    }

    @Test
    void interruptionStopsRetryImmediately() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(InterruptedException.class, () -> ChunkFetchRetry.fetch(() -> {
            calls.incrementAndGet();
            throw new IOException("native chunk request timed out at 4,3");
        }, () -> true, millis -> { throw new InterruptedException("shutting down"); }));
        assertEquals(1, calls.get());
    }

    @Test
    void wrappedTransientErrorStillRetries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ChunkFetchRetry.Result<String> result = ChunkFetchRetry.fetch(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new IOException("node request failed",
                        new IOException("connection reset by peer"));
            }
            return "ok";
        }, () -> true, millis -> {});
        assertEquals("ok", result.value());
        assertEquals(2, calls.get());
    }
}

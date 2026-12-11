package com.servermesh.gateway.chunk;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChunkRewriteLockTest {
    @Test void rewriteOwnsBothMinestomMonitorsAndReleasesOnFailure() {
        Object instance = new Object();
        Object chunk = new Object();
        assertThrows(IllegalStateException.class, () -> ChunkRewriteLock.run(instance, chunk, () -> {
            assertTrue(Thread.holdsLock(instance));
            assertTrue(Thread.holdsLock(chunk));
            throw new IllegalStateException("test failure");
        }));
        assertFalse(Thread.holdsLock(instance));
        assertFalse(Thread.holdsLock(chunk));
    }
}

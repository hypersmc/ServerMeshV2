package com.servermesh.gateway.server;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs gateway shutdown once, regardless of whether it was requested by the
 * console or by the JVM shutdown hook. Concurrent callers wait for completion.
 */
public final class GatewayShutdownCoordinator {
    private final AtomicBoolean started = new AtomicBoolean();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final Runnable cleanup;

    public GatewayShutdownCoordinator(Runnable cleanup) {
        this.cleanup = java.util.Objects.requireNonNull(cleanup, "cleanup");
    }

    public void stop() {
        if (started.compareAndSet(false, true)) {
            try {
                cleanup.run();
            } finally {
                finished.countDown();
            }
            return;
        }
        try {
            finished.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

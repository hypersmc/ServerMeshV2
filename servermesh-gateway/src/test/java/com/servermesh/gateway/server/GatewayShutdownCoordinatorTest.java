package com.servermesh.gateway.server;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayShutdownCoordinatorTest {
    @Test
    void cleanupRunsOnlyOnce() {
        AtomicInteger closes = new AtomicInteger();
        GatewayShutdownCoordinator coordinator = new GatewayShutdownCoordinator(closes::incrementAndGet);
        coordinator.stop();
        coordinator.stop();
        assertEquals(1, closes.get());
    }

    @Test
    void concurrentSignalWaitsForOngoingShutdown() throws Exception {
        AtomicInteger closes = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        GatewayShutdownCoordinator coordinator = new GatewayShutdownCoordinator(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            closes.incrementAndGet();
        });
        Thread console = new Thread(coordinator::stop);
        Thread signal = new Thread(coordinator::stop);
        console.start();
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
        signal.start();
        release.countDown();
        console.join(5000);
        signal.join(5000);
        assertEquals(1, closes.get());
        assertTrue(!console.isAlive() && !signal.isAlive());
    }
}

package com.servermesh.paper.transport;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BoundedChunkPipelineTest {
    @Test
    void captureCanProgressWhileEncoderIsBusy() throws Exception {
        CountDownLatch encodeStarted = new CountDownLatch(1);
        CountDownLatch releaseEncoder = new CountDownLatch(1);
        CountDownLatch secondCaptured = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger failures = new AtomicInteger();

        try (BoundedChunkPipeline<String> pipeline =
                     new BoundedChunkPipeline<>(1, 1, 3, "test-separate")) {
            assertTrue(pipeline.submit(() -> "first", value -> {
                encodeStarted.countDown();
                assertTrue(releaseEncoder.await(3, TimeUnit.SECONDS));
                done.countDown();
            }, error -> failures.incrementAndGet()));
            assertTrue(encodeStarted.await(3, TimeUnit.SECONDS));

            assertTrue(pipeline.submit(() -> {
                secondCaptured.countDown();
                return "second";
            }, value -> done.countDown(), error -> failures.incrementAndGet()));

            // This is impossible when one worker runs capture+encode serially.
            assertTrue(secondCaptured.await(3, TimeUnit.SECONDS));
            assertEquals(2, pipeline.inFlight());
            releaseEncoder.countDown();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(0, failures.get());
        } finally {
            releaseEncoder.countDown();
        }
    }

    @Test
    void inFlightLimitBoundsBothQueuesAndRecoversAfterCompletion() throws Exception {
        CountDownLatch captureStarted = new CountDownLatch(1);
        CountDownLatch releaseCapture = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger failed = new AtomicInteger();

        try (BoundedChunkPipeline<String> pipeline =
                     new BoundedChunkPipeline<>(1, 1, 2, "test-bounded")) {
            assertTrue(pipeline.submit(() -> {
                captureStarted.countDown();
                assertTrue(releaseCapture.await(3, TimeUnit.SECONDS));
                return "first";
            }, value -> done.countDown(), error -> failed.incrementAndGet()));
            assertTrue(captureStarted.await(3, TimeUnit.SECONDS));

            assertTrue(pipeline.submit(() -> "second",
                    value -> done.countDown(), error -> failed.incrementAndGet()));
            assertEquals(2, pipeline.inFlight());
            // A full pipeline rejects synchronously, never holding an unbounded snapshot.
            assertFalse(pipeline.submit(() -> "third", value -> {},
                    error -> failed.incrementAndGet(), 0L));
            releaseCapture.countDown();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(0, failed.get());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (pipeline.inFlight() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(0, pipeline.inFlight());
            assertTrue(pipeline.submit(() -> "fourth", value -> {},
                    error -> failed.incrementAndGet()));
        } finally {
            releaseCapture.countDown();
        }
    }

    @Test
    void boundedWaitHandlesResponseReleaseRaceWithoutOverbooking() throws Exception {
        CountDownLatch holdEncode = new CountDownLatch(1);
        CountDownLatch encodeStarted = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(2);
        AtomicInteger failures = new AtomicInteger();
        try (BoundedChunkPipeline<String> pipeline =
                     new BoundedChunkPipeline<>(1, 1, 1, "test-response-race")) {
            assertTrue(pipeline.submit(() -> "response-1", value -> {
                encodeStarted.countDown();
                assertTrue(holdEncode.await(3, TimeUnit.SECONDS));
                completed.countDown();
            }, e -> failures.incrementAndGet()));
            assertTrue(encodeStarted.await(3, TimeUnit.SECONDS));

            // Gateway has received the first frame, but its replacement
            // can race with Paper's final bookkeeping/permit release.
            Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(75);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                holdEncode.countDown();
            });
            releaser.start();
            long started = System.nanoTime();
            assertTrue(pipeline.submit(() -> "response-2", value -> completed.countDown(),
                    e -> failures.incrementAndGet(), 1000L));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 40);
            assertTrue(completed.await(3, TimeUnit.SECONDS));
            assertEquals(0, failures.get());
            releaser.join();
        } finally {
            holdEncode.countDown();
        }
    }

    @Test
    void capacityWaitIsTimeBoundedAndDoesNotCreateExtraWork() throws Exception {
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try (BoundedChunkPipeline<String> pipeline =
                     new BoundedChunkPipeline<>(1, 1, 1, "test-time-bound")) {
            assertTrue(pipeline.submit(() -> {
                started.countDown();
                assertTrue(hold.await(3, TimeUnit.SECONDS));
                return "held";
            }, value -> {}, e -> {}));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            long before = System.nanoTime();
            assertFalse(pipeline.submit(() -> "must-not-start", value -> {},
                    e -> {}, 80L));
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
            assertTrue(waitedMs >= 60 && waitedMs < 500, "waited " + waitedMs + "ms");
            assertEquals(1, pipeline.inFlight());
        } finally {
            hold.countDown();
        }
    }

    @Test
    void captureAndEncodeFailuresAreReportedAndReleaseCapacity() throws Exception {
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(2);
        try (BoundedChunkPipeline<String> pipeline =
                     new BoundedChunkPipeline<>(1, 1, 2, "test-failure")) {
            assertTrue(pipeline.submit(() -> { throw new IllegalStateException("capture"); },
                    value -> fail("must not encode"),
                    error -> { failures.incrementAndGet(); done.countDown(); }));
            assertTrue(pipeline.submit(() -> "encoded",
                    value -> { throw new IllegalStateException("encode"); },
                    error -> { failures.incrementAndGet(); done.countDown(); }));
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(2, failures.get());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (pipeline.inFlight() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(0, pipeline.inFlight());
        }
    }

    @Test
    void closedPipelineDoesNotAdmitNewRequests() {
        BoundedChunkPipeline<String> pipeline =
                new BoundedChunkPipeline<>(1, 1, 2, "test-closed");
        pipeline.close();
        pipeline.close();
        assertFalse(pipeline.submit(() -> "test", value -> {},
                error -> fail("should never execute")));
    }
}

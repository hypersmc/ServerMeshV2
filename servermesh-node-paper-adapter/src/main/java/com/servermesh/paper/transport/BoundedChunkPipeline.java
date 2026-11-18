package com.servermesh.paper.transport;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Session-scoped, bounded two-stage native chunk scheduler.
 *
 * The capture stage is allowed to block waiting for the Paper main thread.
 * The encode stage never waits on a Bukkit task and can progress independently.
 * An end-to-end permit covers both queues, so even under heavy loading the
 * number of retained ChunkSnapshot objects is strictly bounded.
 *
 * Each socket connection gets its own pipeline: a replacement connection
 * cannot inherit stale in-flight requests or response writers.
 */
final class BoundedChunkPipeline<T> implements AutoCloseable {
    @FunctionalInterface
    interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    interface CheckedConsumer<T> {
        void accept(T value) throws Exception;
    }

    private final Semaphore slots;
    private final int maximumInFlight;
    private final ThreadPoolExecutor captureExecutor;
    private final ThreadPoolExecutor encodeExecutor;
    private final AtomicBoolean closed = new AtomicBoolean();

    BoundedChunkPipeline(int captureThreads, int encodeThreads, int maximumInFlight,
                         String namePrefix) {
        if (captureThreads < 1 || encodeThreads < 1 || maximumInFlight < captureThreads) {
            throw new IllegalArgumentException("Invalid native chunk pipeline bounds");
        }
        this.maximumInFlight = maximumInFlight;
        this.slots = new Semaphore(maximumInFlight);
        this.captureExecutor = executor(captureThreads, maximumInFlight, namePrefix + "-capture");
        this.encodeExecutor = executor(encodeThreads, maximumInFlight, namePrefix + "-encode");
    }

    private static ThreadPoolExecutor executor(int threads, int queueCapacity, String threadName) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(threads, threads, 0L,
                TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueCapacity),
                runnable -> {
                    Thread thread = new Thread(runnable, threadName);
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        executor.prestartAllCoreThreads();
        return executor;
    }

    /**
     * Returns false if the session is closed or its bounded capacity is full.
     * The caller must send a protocol error for a rejected request.
     * Accepted work invokes exactly one of encode or onError, and releases
     * its permit even when the encoding or error response fails.
     */
    boolean submit(CheckedSupplier<T> capture, CheckedConsumer<T> encode,
                   Consumer<Exception> onError) {
        if (closed.get() || !slots.tryAcquire()) return false;
        try {
            captureExecutor.execute(() -> {
                T captured;
                try {
                    captured = capture.get();
                } catch (Exception e) {
                    try {
                        onError.accept(e);
                    } finally {
                        slots.release();
                    }
                    return;
                }
                try {
                    encodeExecutor.execute(() -> {
                        try {
                            encode.accept(captured);
                        } catch (Exception e) {
                            onError.accept(e);
                        } finally {
                            slots.release();
                        }
                    });
                } catch (RejectedExecutionException e) {
                    try {
                        onError.accept(e);
                    } finally {
                        slots.release();
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            slots.release();
            return false;
        }
    }

    int inFlight() {
        return maximumInFlight - slots.availablePermits();
    }

    int captureQueued() {
        return captureExecutor.getQueue().size();
    }

    int encodeQueued() {
        return encodeExecutor.getQueue().size();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        captureExecutor.shutdownNow();
        encodeExecutor.shutdownNow();
    }
}

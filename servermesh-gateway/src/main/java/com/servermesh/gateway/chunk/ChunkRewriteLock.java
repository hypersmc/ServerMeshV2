package com.servermesh.gateway.chunk;

/** Same monitor ordering as Minestom InstanceContainer block mutation. */
final class ChunkRewriteLock {
    private ChunkRewriteLock() {}

    static void run(Object instance, Object chunk, Runnable rewrite) {
        synchronized (instance) {
            synchronized (chunk) {
                rewrite.run();
            }
        }
    }
}

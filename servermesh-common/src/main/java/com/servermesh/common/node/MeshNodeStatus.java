package com.servermesh.common.node;

import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.WorldIdentity;

import java.util.List;

/**
 * Lightweight shard status pushed over the persistent mesh transport.
 */
public record MeshNodeStatus(
        String shardId,
        String dimension,
        String backend,
        String time,
        int authorityPlayers,
        int shadowPlayers,
        int preparedPlayers,
        int warmedChunks,
        int blockOverrides,
        int entities,
        int chunkCacheEntries,
        long chunkCacheHits,
        long chunkCacheMisses,
        long chunkCacheDirtyInvalidations,
        List<MeshPlayerSnapshot> authorityPlayerSnapshots,
        List<MeshPlayerSnapshot> shadowPlayerSnapshots,
        List<MeshPlayerSnapshot> preparedPlayerSnapshots,
        List<MeshEntitySnapshot> entitySnapshots,
        WorldIdentity worldIdentity
) {
    /** Compatibility for existing STATUS producers while migrating. Missing identities
     * are deliberately rejected when world-profile enforcement is enabled. */
    public MeshNodeStatus(String shardId, String dimension, String backend, String time,
                          int authorityPlayers, int shadowPlayers, int preparedPlayers,
                          int warmedChunks, int blockOverrides, int entities, int chunkCacheEntries,
                          long chunkCacheHits, long chunkCacheMisses, long chunkCacheDirtyInvalidations,
                          List<MeshPlayerSnapshot> authorityPlayerSnapshots,
                          List<MeshPlayerSnapshot> shadowPlayerSnapshots,
                          List<MeshPlayerSnapshot> preparedPlayerSnapshots,
                          List<MeshEntitySnapshot> entitySnapshots) {
        this(shardId, dimension, backend, time, authorityPlayers, shadowPlayers, preparedPlayers,
                warmedChunks, blockOverrides, entities, chunkCacheEntries, chunkCacheHits, chunkCacheMisses,
                chunkCacheDirtyInvalidations, authorityPlayerSnapshots, shadowPlayerSnapshots,
                preparedPlayerSnapshots, entitySnapshots, null);
    }

    public MeshNodeStatus(String shardId,
                          String backend,
                          String time,
                          int authorityPlayers,
                          int shadowPlayers,
                          int preparedPlayers,
                          int warmedChunks,
                          int blockOverrides,
                          int entities,
                          int chunkCacheEntries,
                          long chunkCacheHits,
                          long chunkCacheMisses,
                          long chunkCacheDirtyInvalidations,
                          List<MeshPlayerSnapshot> authorityPlayerSnapshots,
                          List<MeshPlayerSnapshot> shadowPlayerSnapshots,
                          List<MeshPlayerSnapshot> preparedPlayerSnapshots,
                          List<MeshEntitySnapshot> entitySnapshots) {
        this(shardId, MeshDimension.OVERWORLD, backend, time, authorityPlayers, shadowPlayers, preparedPlayers,
                warmedChunks, blockOverrides, entities, chunkCacheEntries, chunkCacheHits, chunkCacheMisses,
                chunkCacheDirtyInvalidations, authorityPlayerSnapshots, shadowPlayerSnapshots, preparedPlayerSnapshots,
                entitySnapshots, null);
    }

    public MeshNodeStatus {
        dimension = MeshDimension.normalize(dimension);
        backend = backend == null || backend.isBlank() ? "unknown" : backend;
        authorityPlayerSnapshots = authorityPlayerSnapshots == null ? List.of() : List.copyOf(authorityPlayerSnapshots);
        shadowPlayerSnapshots = shadowPlayerSnapshots == null ? List.of() : List.copyOf(shadowPlayerSnapshots);
        preparedPlayerSnapshots = preparedPlayerSnapshots == null ? List.of() : List.copyOf(preparedPlayerSnapshots);
        entitySnapshots = entitySnapshots == null ? List.of() : List.copyOf(entitySnapshots);
    }
}

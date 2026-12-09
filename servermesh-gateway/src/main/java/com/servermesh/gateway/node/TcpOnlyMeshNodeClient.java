package com.servermesh.gateway.node;

import com.servermesh.common.blockentity.BlockEntityRequest;
import com.servermesh.common.blockentity.BlockEntityResponse;
import com.servermesh.common.blockentity.BlockEntityUpdateRequest;
import com.servermesh.common.blockentity.BlockEntityUpdateResponse;
import com.servermesh.common.entity.EntityInteractionRequest;
import com.servermesh.common.entity.EntityInteractionResponse;
import com.servermesh.common.entity.EntityStreamRequest;
import com.servermesh.common.entity.EntityStreamResponse;
import com.servermesh.common.entity.EntityTransferRequest;
import com.servermesh.common.entity.EntityTransferResponse;
import com.servermesh.common.player.AuthorityUpdateRequest;
import com.servermesh.common.player.BackendPlayerInventoryRequest;
import com.servermesh.common.player.BackendPlayerInventoryResponse;
import com.servermesh.common.player.BackendPlayerSessionActivateRequest;
import com.servermesh.common.player.BackendPlayerStateRequest;
import com.servermesh.common.player.BackendPlayerStateResponse;
import com.servermesh.common.player.BackendPlayerSessionCloseRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenResponse;
import com.servermesh.common.player.BackendPlayerSessionStatusRequest;
import com.servermesh.common.player.BackendPlayerSessionStatusResponse;
import com.servermesh.common.player.BackendPlayerTeleportRequest;
import com.servermesh.common.player.PlayerAuthorityRequest;
import com.servermesh.common.player.PlayerDamageRequest;
import com.servermesh.common.player.PlayerDamageResponse;
import com.servermesh.common.player.PlayerCommandRequest;
import com.servermesh.common.player.PlayerCommandResponse;
import com.servermesh.common.player.PlayerFoodRequest;
import com.servermesh.common.player.PlayerFoodResponse;
import com.servermesh.common.player.PlayerInputFrame;
import com.servermesh.common.player.PlayerRespawnRequest;
import com.servermesh.common.player.PlayerRespawnResponse;
import com.servermesh.common.player.PlayerShadowUpdateRequest;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.nodeapi.MeshNodeClient;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import java.io.IOException;
import com.servermesh.common.world.DimensionedChunkKey;
import com.servermesh.gateway.config.GatewayConfig;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * STRICT TCP-ONLY gateway data/control client. No HTTP client or fallback
 * exists in this class. Native framed TCP owns bulk chunks; authenticated
 * persistent request/reply handles small operations. Health uses STATUS.
 *
 * Non-idempotent operations are never retried after ambiguous timeouts.
 */
public final class TcpOnlyMeshNodeClient implements MeshNodeClient {
    private final PersistentTransportServer control;
    private final NativeChunkDataServer chunks;
    private final PersistentNodeRegistry statuses;
    private final GatewayConfig config;
    private final Duration requestTimeout;
    private final ExecutorService async = Executors.newFixedThreadPool(4, runnable -> {
        Thread t = new Thread(runnable, "servermesh-tcp-only-actions");
        t.setDaemon(true);
        return t;
    });

    private record ChunkId(String shardId, DimensionedChunkKey chunk) {}
    private final Map<ChunkId, ChunkSnapshot> cache = new ConcurrentHashMap<>();
    private final Map<ChunkId, AtomicLong> generations = new ConcurrentHashMap<>();

    public TcpOnlyMeshNodeClient(PersistentTransportServer control, NativeChunkDataServer chunks,
                                 PersistentNodeRegistry statuses, GatewayConfig config) {
        this.control = java.util.Objects.requireNonNull(control, "control");
        this.chunks = java.util.Objects.requireNonNull(chunks, "native chunks");
        this.statuses = java.util.Objects.requireNonNull(statuses, "persistent status");
        this.config = java.util.Objects.requireNonNull(config, "config");
        requestTimeout = Duration.ofMillis(Math.max(100L, config.persistentTransportRequestTimeoutMillis));
    }

    private ChunkId chunkId(ShardRoute shard, int x, int z) {
        return new ChunkId(shard.shardId(), new DimensionedChunkKey(shard.dimension(), x, z));
    }

    /** Invalidate only an affected chunk, including in-flight snapshot cache writes. */
    @Override
    public void invalidateChunk(String shardId, String dimension, int chunkX, int chunkZ) {
        ChunkId key = new ChunkId(shardId, new DimensionedChunkKey(dimension, chunkX, chunkZ));
        generations.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        cache.remove(key);
    }

    @Override
    public int invalidateShard(String shardId) {
        int count = 0;
        for (ChunkId id : cache.keySet()) {
            if (id.shardId().equals(shardId)) {
                invalidateChunk(shardId, id.chunk().dimension(), id.chunk().chunkX(), id.chunk().chunkZ());
                count++;
            }
        }
        return count;
    }

    @Override
    public ChunkSnapshot chunkSnapshot(ShardRoute shard, int chunkX, int chunkZ)
            throws IOException, InterruptedException {
        ChunkId key = chunkId(shard, chunkX, chunkZ);
        ChunkSnapshot existing = cache.get(key);
        if (existing != null) return existing;
        AtomicLong generation = generations.computeIfAbsent(key, k -> new AtomicLong());
        long before = generation.get();
        ChunkSnapshot result = chunks.request(shard, chunkX, chunkZ, config.nativeChunkTransportTimeoutMillis);
        if (before == generation.get()) cache.put(key, result);
        return result;
    }

    private <T> T rpc(ShardRoute shard, String endpoint, Object request, Class<T> type)
            throws IOException, InterruptedException {
        return rpc(shard, endpoint, request, type, requestTimeout);
    }

    private <T> T rpc(ShardRoute shard, String endpoint, Object request, Class<T> type, Duration timeout)
            throws IOException, InterruptedException {
        if (shard == null || !control.hasSession(shard.shardId())) {
            throw new IOException("mTLS control channel disconnected; refusing HTTP fallback");
        }
        try {
            return control.request(shard.shardId(), endpoint, request, type, timeout);
        } catch (TimeoutException timeoutError) {
            throw new IOException("TCP operation outcome uncertain (no retry): shard=" +
                    shard.shardId() + " endpoint=" + endpoint, timeoutError);
        }
    }

    private void fire(ShardRoute shard, String endpoint, Object request) {
        async.execute(() -> {
            try {
                rpc(shard, endpoint, request, Ack.class);
            } catch (Exception e) {
                System.err.printf("[gateway] tcp-only action %s %s failed: %s%n",
                        shard.shardId(), endpoint, e.getMessage());
            }
        });
    }

    @Override public void prewarm(ShardRoute s, PrewarmChunksRequest r) { fire(s, MeshNodeEndpoints.PREWARM_CHUNKS, r); }
    @Override public void promote(ShardRoute s, AuthorityUpdateRequest r) { fire(s, MeshNodeEndpoints.AUTHORITY_PROMOTE, r); }
    @Override public void demote(ShardRoute s, AuthorityUpdateRequest r) { fire(s, MeshNodeEndpoints.AUTHORITY_DEMOTE, r); }
    @Override public void input(ShardRoute s, PlayerInputFrame r) { fire(s, MeshNodeEndpoints.INPUT_PLAYER, r); }
    @Override public void shadowPlayer(ShardRoute s, PlayerShadowUpdateRequest r) { fire(s, MeshNodeEndpoints.PLAYER_SHADOW, r); }

    @Override public Ack preparePlayerImport(ShardRoute s, PlayerAuthorityRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_PREPARE_IMPORT, r, Ack.class);
    }
    @Override public Ack promotePlayer(ShardRoute s, PlayerAuthorityRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_PROMOTE, r, Ack.class);
    }
    @Override public Ack demotePlayer(ShardRoute s, PlayerAuthorityRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_DEMOTE, r, Ack.class);
    }

    @Override public BlockMutationResponse mutateBlock(ShardRoute s, BlockMutationRequest r)
            throws IOException, InterruptedException {
        invalidateChunk(s.shardId(), r.dimension(), Math.floorDiv(r.blockX(), 16), Math.floorDiv(r.blockZ(), 16));
        // Ambiguous timeout is NEVER replayed. Paper sends authoritative deltas
        // separately; each ordinary mutation response is now a compact ACK.
        return rpc(s, MeshNodeEndpoints.BLOCK_MUTATE, r, BlockMutationResponse.class,
                Duration.ofMillis(Math.max(requestTimeout.toMillis(), config.persistentTransportBlockMutationTimeoutMillis)));
    }
    @Override public BlockEntityResponse blockEntity(ShardRoute s, BlockEntityRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.BLOCK_ENTITY, r, BlockEntityResponse.class);
    }
    @Override public BlockEntityUpdateResponse updateBlockEntity(ShardRoute s, BlockEntityUpdateRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.BLOCK_ENTITY_UPDATE, r, BlockEntityUpdateResponse.class);
    }
    @Override public WorkstationActionResponse workstationAction(ShardRoute s, WorkstationActionRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.WORKSTATION_ACTION, r, WorkstationActionResponse.class);
    }
    @Override public EntityStreamResponse entitiesNear(ShardRoute s, EntityStreamRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.ENTITIES_NEAR, r, EntityStreamResponse.class);
    }
    @Override public EntityInteractionResponse interactEntity(ShardRoute s, EntityInteractionRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.ENTITY_INTERACT, r, EntityInteractionResponse.class);
    }
    @Override public EntityTransferResponse importEntity(ShardRoute s, EntityTransferRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.ENTITY_IMPORT, r, EntityTransferResponse.class);
    }
    @Override public EntityTransferResponse exportEntity(ShardRoute s, EntityTransferRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.ENTITY_EXPORT, r, EntityTransferResponse.class);
    }
    @Override public PlayerStreamResponse playersNear(ShardRoute s, PlayerStreamRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYERS_NEAR, r, PlayerStreamResponse.class);
    }
    @Override public PlayerDamageResponse damagePlayer(ShardRoute s, PlayerDamageRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_DAMAGE, r, PlayerDamageResponse.class);
    }
    @Override public com.servermesh.common.world.WorldEnvironmentSnapshot worldEnvironment(ShardRoute s)
            throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.WORLD_ENVIRONMENT_GET, java.util.Map.of(),
                com.servermesh.common.world.WorldEnvironmentSnapshot.class, Duration.ofSeconds(2));
    }

    @Override public Ack applyWorldEnvironment(ShardRoute s, com.servermesh.common.world.WorldEnvironmentSnapshot state)
            throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.WORLD_ENVIRONMENT_APPLY, state, Ack.class, Duration.ofSeconds(2));
    }

    @Override public PlayerCommandResponse commandPlayer(ShardRoute s, PlayerCommandRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_COMMAND, r, PlayerCommandResponse.class);
    }
    @Override public BackendPlayerSessionOpenResponse openBackendPlayerSession(ShardRoute s, BackendPlayerSessionOpenRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_OPEN, r, BackendPlayerSessionOpenResponse.class);
    }
    @Override public BackendPlayerSessionStatusResponse backendPlayerSessionStatus(ShardRoute s, BackendPlayerSessionStatusRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_STATUS, r, BackendPlayerSessionStatusResponse.class);
    }
    @Override public BackendPlayerInventoryResponse backendPlayerInventory(ShardRoute s, BackendPlayerInventoryRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY, r, BackendPlayerInventoryResponse.class);
    }
    @Override public BackendPlayerStateResponse backendPlayerState(ShardRoute s, BackendPlayerStateRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_STATE, r, BackendPlayerStateResponse.class);
    }
    @Override public Ack activateBackendPlayerSession(ShardRoute s, BackendPlayerSessionActivateRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_ACTIVATE, r, Ack.class);
    }
    @Override public Ack teleportBackendPlayerSession(ShardRoute s, BackendPlayerTeleportRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_TELEPORT, r, Ack.class);
    }
    @Override public Ack closeBackendPlayerSession(ShardRoute s, BackendPlayerSessionCloseRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_BACKEND_CLOSE, r, Ack.class);
    }
    @Override public PlayerFoodResponse consumeFood(ShardRoute s, PlayerFoodRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_FOOD, r, PlayerFoodResponse.class);
    }
    @Override public PlayerRespawnResponse respawnPlayer(ShardRoute s, PlayerRespawnRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PLAYER_RESPAWN, r, PlayerRespawnResponse.class);
    }
    @Override public PortalResolveResponse resolvePortal(ShardRoute s, PortalResolveRequest r) throws IOException, InterruptedException {
        return rpc(s, MeshNodeEndpoints.PORTAL_RESOLVE, r, PortalResolveResponse.class);
    }

    @Override
    public boolean health(ShardRoute shard, Duration timeout) {
        // Health probe timeout is a caller wait budget, NOT a new heartbeat TTL.
        // Paper typically sends STATUS every 500ms, so a 200ms safe-join
        // probe must not treat a healthy connection as stale.
        return shard != null && control.hasSession(shard.shardId())
                && statuses.isFresh(shard.shardId(),
                        Math.max(500L, config.persistentTransportHeartbeatTimeoutMillis));
    }

    @Override public void close() {
        async.shutdownNow();
        cache.clear();
        generations.clear();
    }
}

package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.servermesh.common.world.DimensionedChunkKey;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotRequest;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.nodeapi.MeshNodeClient;
import com.servermesh.nodeapi.MeshNodeEndpoints;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HttpMeshNodeClient implements MeshNodeClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final ObjectMapper mapper;
    private final HttpClient client;
    private final boolean binaryChunks;
    private final Set<String> legacyOnlyShards = ConcurrentHashMap.newKeySet();
    private final AtomicLong binaryTransfers = new AtomicLong();
    private final AtomicLong binaryBytes = new AtomicLong();
    private final ExecutorService async = Executors.newFixedThreadPool(4);
    private final Map<String, Map<DimensionedChunkKey, ChunkSnapshot>> chunkCache = new ConcurrentHashMap<>();

    /**
     * Highest block-mutation sequence that has been issued for each shard chunk.
     *
     * Block interactions are deliberately optimistic on the gateway so the client gets an
     * immediate single-block update. HTTP responses can arrive out of order, though. Without
     * this guard an older mutation response could overwrite the shard chunk cache with an
     * older snapshot, and later chunk refreshes would make already-placed blocks vanish and
     * reappear.
     */
    private final Map<String, Map<DimensionedChunkKey, Long>> latestMutationSequenceByChunk = new ConcurrentHashMap<>();

    public HttpMeshNodeClient(ObjectMapper mapper) {
        this(mapper, false);
    }

    public HttpMeshNodeClient(ObjectMapper mapper, boolean binaryChunks) {
        this.mapper = mapper;
        this.binaryChunks = binaryChunks;
        this.client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .build();
    }

    @Override
    public int invalidateShard(String shardId) {
        legacyOnlyShards.remove(shardId);
        Map<DimensionedChunkKey, ChunkSnapshot> removed = chunkCache.remove(shardId);
        return removed == null ? 0 : removed.size();
    }

    @Override
    public ChunkSnapshot chunkSnapshot(ShardRoute shard, int chunkX, int chunkZ) throws IOException, InterruptedException {
        Map<DimensionedChunkKey, ChunkSnapshot> perShard = chunkCache.computeIfAbsent(shard.shardId(), ignored -> new ConcurrentHashMap<>());
        DimensionedChunkKey key = new DimensionedChunkKey(shard.dimension(), chunkX, chunkZ);
        ChunkSnapshot cached = perShard.get(key);
        if (cached != null) return cached;

        ChunkSnapshotRequest request = new ChunkSnapshotRequest(shard.dimension(), chunkX, chunkZ);
        ChunkSnapshot snapshot = binaryChunks && !legacyOnlyShards.contains(shard.shardId())
                ? postBinarySnapshot(shard, request)
                : post(shard, MeshNodeEndpoints.CHUNK_SNAPSHOT, request, ChunkSnapshot.class);
        perShard.put(key, snapshot);
        return snapshot;
    }

    @Override
    public void prewarm(ShardRoute shard, PrewarmChunksRequest request) {
        fireAndForget(shard, MeshNodeEndpoints.PREWARM_CHUNKS, request);
    }

    @Override
    public void promote(ShardRoute shard, AuthorityUpdateRequest request) {
        fireAndForget(shard, MeshNodeEndpoints.AUTHORITY_PROMOTE, request);
    }

    @Override
    public void demote(ShardRoute shard, AuthorityUpdateRequest request) {
        fireAndForget(shard, MeshNodeEndpoints.AUTHORITY_DEMOTE, request);
    }

    @Override
    public void input(ShardRoute shard, PlayerInputFrame frame) {
        fireAndForget(shard, MeshNodeEndpoints.INPUT_PLAYER, frame);
    }

    @Override
    public Ack preparePlayerImport(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_PREPARE_IMPORT, request, Ack.class);
    }

    @Override
    public Ack promotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_PROMOTE, request, Ack.class);
    }

    @Override
    public Ack demotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_DEMOTE, request, Ack.class);
    }

    @Override
    public void shadowPlayer(ShardRoute shard, PlayerShadowUpdateRequest request) {
        fireAndForget(shard, MeshNodeEndpoints.PLAYER_SHADOW, request);
    }

    @Override
    public BlockMutationResponse mutateBlock(ShardRoute shard, BlockMutationRequest request) throws IOException, InterruptedException {
        int requestChunkX = Math.floorDiv(request.blockX(), 16);
        int requestChunkZ = Math.floorDiv(request.blockZ(), 16);
        DimensionedChunkKey requestChunkKey = new DimensionedChunkKey(request.dimension(), requestChunkX, requestChunkZ);

        latestMutationSequenceByChunk
                .computeIfAbsent(shard.shardId(), ignored -> new ConcurrentHashMap<>())
                .merge(requestChunkKey, request.sequence(), Math::max);

        BlockMutationResponse response = post(shard, MeshNodeEndpoints.BLOCK_MUTATE, request, BlockMutationResponse.class);
        if (response.ok() && response.snapshot() != null) {
            Map<DimensionedChunkKey, Long> perShardSeq = latestMutationSequenceByChunk
                    .computeIfAbsent(shard.shardId(), ignored -> new ConcurrentHashMap<>());
            Long latestSequence = perShardSeq.get(requestChunkKey);

            if (latestSequence != null && latestSequence == request.sequence()) {
                Map<DimensionedChunkKey, ChunkSnapshot> perShard = chunkCache.computeIfAbsent(shard.shardId(), ignored -> new ConcurrentHashMap<>());
                DimensionedChunkKey snapshotKey = new DimensionedChunkKey(response.snapshot().dimension(), response.snapshot().chunkX(), response.snapshot().chunkZ());
                perShard.put(snapshotKey, response.snapshot());
            }
        }
        return response;
    }

    @Override
    public BlockEntityResponse blockEntity(ShardRoute shard, BlockEntityRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.BLOCK_ENTITY, request, BlockEntityResponse.class);
    }

    @Override
    public BlockEntityUpdateResponse updateBlockEntity(ShardRoute shard, BlockEntityUpdateRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.BLOCK_ENTITY_UPDATE, request, BlockEntityUpdateResponse.class);
    }

    @Override
    public WorkstationActionResponse workstationAction(ShardRoute shard, WorkstationActionRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.WORKSTATION_ACTION, request, WorkstationActionResponse.class);
    }

    @Override
    public EntityStreamResponse entitiesNear(ShardRoute shard, EntityStreamRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.ENTITIES_NEAR, request, EntityStreamResponse.class);
    }

    @Override
    public EntityInteractionResponse interactEntity(ShardRoute shard, EntityInteractionRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.ENTITY_INTERACT, request, EntityInteractionResponse.class);
    }

    @Override
    public EntityTransferResponse importEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.ENTITY_IMPORT, request, EntityTransferResponse.class);
    }

    @Override
    public EntityTransferResponse exportEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.ENTITY_EXPORT, request, EntityTransferResponse.class);
    }

    @Override
    public PlayerStreamResponse playersNear(ShardRoute shard, PlayerStreamRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYERS_NEAR, request, PlayerStreamResponse.class);
    }

    @Override
    public PlayerDamageResponse damagePlayer(ShardRoute shard, PlayerDamageRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_DAMAGE, request, PlayerDamageResponse.class);
    }

    @Override
    public PlayerRespawnResponse respawnPlayer(ShardRoute shard, PlayerRespawnRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_RESPAWN, request, PlayerRespawnResponse.class);
    }

    @Override
    public PlayerCommandResponse commandPlayer(ShardRoute shard, PlayerCommandRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_COMMAND, request, PlayerCommandResponse.class);
    }

    @Override
    public BackendPlayerSessionOpenResponse openBackendPlayerSession(ShardRoute shard, BackendPlayerSessionOpenRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_OPEN, request, BackendPlayerSessionOpenResponse.class);
    }

    @Override
    public BackendPlayerSessionStatusResponse backendPlayerSessionStatus(ShardRoute shard, BackendPlayerSessionStatusRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_STATUS, request, BackendPlayerSessionStatusResponse.class);
    }

    @Override
    public BackendPlayerInventoryResponse backendPlayerInventory(ShardRoute shard, BackendPlayerInventoryRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY, request, BackendPlayerInventoryResponse.class);
    }

    @Override
    public BackendPlayerStateResponse backendPlayerState(ShardRoute shard, BackendPlayerStateRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_STATE, request, BackendPlayerStateResponse.class);
    }

    @Override
    public Ack activateBackendPlayerSession(ShardRoute shard, BackendPlayerSessionActivateRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_ACTIVATE, request, Ack.class);
    }

    @Override
    public Ack teleportBackendPlayerSession(ShardRoute shard, BackendPlayerTeleportRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_TELEPORT, request, Ack.class);
    }

    @Override
    public Ack closeBackendPlayerSession(ShardRoute shard, BackendPlayerSessionCloseRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_BACKEND_CLOSE, request, Ack.class);
    }

    @Override
    public PlayerFoodResponse consumeFood(ShardRoute shard, PlayerFoodRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PLAYER_FOOD, request, PlayerFoodResponse.class);
    }


    @Override
    public PortalResolveResponse resolvePortal(ShardRoute shard, PortalResolveRequest request) throws IOException, InterruptedException {
        return post(shard, MeshNodeEndpoints.PORTAL_RESOLVE, request, PortalResolveResponse.class);
    }

    @Override
    public boolean health(ShardRoute shard, Duration timeout) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(shard.endpoint() + MeshNodeEndpoints.HEALTH))
                    .timeout(timeout)
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (Exception e) {
            return false;
        }
    }


    @Override
    public void close() {
        async.shutdownNow();
    }

    private void fireAndForget(ShardRoute shard, String path, Object body) {
        async.submit(() -> {
            try {
                post(shard, path, body, Ack.class);
            } catch (Exception e) {
                System.err.printf("[gateway] %s %s failed: %s%n", shard.shardId(), path, e.getMessage());
            }
        });
    }

    private ChunkSnapshot postBinarySnapshot(ShardRoute shard, ChunkSnapshotRequest request)
            throws IOException, InterruptedException {
        byte[] json = mapper.writeValueAsBytes(request);
        HttpRequest httpRequest = HttpRequest.newBuilder(
                        URI.create(shard.endpoint() + MeshNodeEndpoints.CHUNK_SNAPSHOT_BINARY))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", ChunkSnapshotBinaryCodec.CONTENT_TYPE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(json))
                .build();
        long started = System.nanoTime();
        HttpResponse<byte[]> response = client.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());

        // The old Paper adapter returns exactly 'not found' for an unregistered
        // endpoint. Do not silently retry a valid endpoint's out-of-bounds 404,
        // or malformed binary payloads, as a second expensive snapshot request.
        if (response.statusCode() == 404
                && "not found".equals(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8))) {
            legacyOnlyShards.add(shard.shardId());
            System.out.printf("[gateway] %s has no binary chunk endpoint; using legacy JSON until reconnect%n",
                    shard.shardId());
            return post(shard, MeshNodeEndpoints.CHUNK_SNAPSHOT, request, ChunkSnapshot.class);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " from " + shard.shardId()
                    + " binary chunk endpoint: "
                    + new String(response.body(), java.nio.charset.StandardCharsets.UTF_8).substring(
                            0, Math.min(response.body().length, 240)));
        }
        String mime = response.headers().firstValue("Content-Type").orElse("");
        if (!mime.startsWith(ChunkSnapshotBinaryCodec.CONTENT_TYPE)) {
            throw new IOException("unexpected binary chunk Content-Type from " + shard.shardId() + ": " + mime);
        }
        ChunkSnapshot snapshot = ChunkSnapshotBinaryCodec.decode(response.body(), mapper);
        if (!shard.shardId().equals(snapshot.shardId())
                || !shard.dimension().equals(snapshot.dimension())
                || snapshot.chunkX() != request.chunkX() || snapshot.chunkZ() != request.chunkZ()) {
            throw new IOException("binary chunk identity mismatch from " + shard.shardId());
        }
        long count = binaryTransfers.incrementAndGet();
        long totalBytes = binaryBytes.addAndGet(response.body().length);
        if (count % 128 == 0) {
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
            System.out.printf("[gateway] binary chunks=%d compressedBytes=%d avgBytes=%d latestRequestMs=%d%n",
                    count, totalBytes, totalBytes / count, elapsedMillis);
        }
        return snapshot;
    }

    private <T> T post(ShardRoute shard, String path, Object body, Class<T> responseType) throws IOException, InterruptedException {
        byte[] json = mapper.writeValueAsBytes(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create(shard.endpoint() + path))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " from " + shard.shardId() + " " + path + ": " + response.body());
        }
        return mapper.readValue(response.body(), responseType);
    }
}
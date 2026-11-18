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
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.nodeapi.MeshNodeClient;
import com.servermesh.nodeapi.MeshNodeEndpoints;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/**
 * MeshNodeClient wrapper that prefers the persistent JSON-lines request/reply channel
 * for small control/gameplay operations and falls back to the HTTP client when needed.
 *
 * Chunk snapshots remain on the separate native data transport. Small operations
 * use control TCP; large block mutation replies are opt-in until they can use
 * dedicated binary frames without delaying control messages.
 */
public final class PersistentRequestReplyMeshNodeClient implements MeshNodeClient {
    private final MeshNodeClient fallback;
    private final HttpMeshNodeClient sharedCacheClient;
    private final PersistentTransportServer transport;
    private final GatewayConfig config;
    private final Duration requestTimeout;
    private final ExecutorService fireAndForget = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "servermesh-persistent-ff");
        thread.setDaemon(true);
        return thread;
    });

    public PersistentRequestReplyMeshNodeClient(ObjectMapper mapper,
                                         MeshNodeClient fallback,
                                         PersistentTransportServer transport,
                                         GatewayConfig config) {
        this.fallback = fallback;
        this.sharedCacheClient = fallback instanceof HttpMeshNodeClient http ? http : null;
        this.transport = transport;
        this.config = config;
        this.requestTimeout = Duration.ofMillis(Math.max(100L, config.persistentTransportRequestTimeoutMillis));
    }

    @Override
    public int invalidateShard(String shardId) {
        return fallback.invalidateShard(shardId);
    }

    @Override
    public ChunkSnapshot chunkSnapshot(ShardRoute shard, int chunkX, int chunkZ) throws IOException, InterruptedException {
        return fallback.chunkSnapshot(shard, chunkX, chunkZ);
    }

    @Override
    public void prewarm(ShardRoute shard, PrewarmChunksRequest request) {
        if (!config.persistentTransportUseForPrewarm) {
            fallback.prewarm(shard, request);
            return;
        }
        // Do not re-run an already accepted expensive prewarm over HTTP merely
        // because its TCP acknowledgement was delayed or lost.
        fireAndForget.submit(() -> {
            if (!canUsePersistent(shard)) {
                fallback.prewarm(shard, request);
                return;
            }
            try {
                transport.request(shard.shardId(), MeshNodeEndpoints.PREWARM_CHUNKS,
                        request, Ack.class, Duration.ofMillis(Math.max(30000L,
                                config.persistentTransportRequestTimeoutMillis)));
            } catch (Exception e) {
                System.err.printf("[gateway] persistent prewarm on %s uncertain: %s (no HTTP replay)%n",
                        shard.shardId(), e.getMessage());
            }
        });
    }

    @Override
    public void promote(ShardRoute shard, AuthorityUpdateRequest request) {
        persistentFireAndForget(shard, MeshNodeEndpoints.AUTHORITY_PROMOTE, request, () -> fallback.promote(shard, request));
    }

    @Override
    public void demote(ShardRoute shard, AuthorityUpdateRequest request) {
        persistentFireAndForget(shard, MeshNodeEndpoints.AUTHORITY_DEMOTE, request, () -> fallback.demote(shard, request));
    }

    @Override
    public void input(ShardRoute shard, PlayerInputFrame frame) {
        persistentFireAndForget(shard, MeshNodeEndpoints.INPUT_PLAYER, frame, () -> fallback.input(shard, frame));
    }

    @Override
    public Ack preparePlayerImport(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_PREPARE_IMPORT, request, Ack.class,
                () -> fallback.preparePlayerImport(shard, request));
    }

    @Override
    public Ack promotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_PROMOTE, request, Ack.class,
                () -> fallback.promotePlayer(shard, request));
    }

    @Override
    public Ack demotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_DEMOTE, request, Ack.class,
                () -> fallback.demotePlayer(shard, request));
    }

    @Override
    public void shadowPlayer(ShardRoute shard, PlayerShadowUpdateRequest request) {
        persistentFireAndForget(shard, MeshNodeEndpoints.PLAYER_SHADOW, request, () -> fallback.shadowPlayer(shard, request));
    }

    @Override
    public BlockMutationResponse mutateBlock(ShardRoute shard, BlockMutationRequest request) throws IOException, InterruptedException {
        if (!config.persistentTransportUseForBlockMutations || !canUsePersistent(shard)
                || sharedCacheClient == null) {
            return fallback.mutateBlock(shard, request);
        }
        // Register the request before issuing the mutation, preserving the existing
        // out-of-order response guard for the shared gateway chunk cache.
        sharedCacheClient.mutationIssued(shard, request);
        // A timeout/disconnect after sending is ambiguous: Paper may already have
        // changed the world. NEVER retry this mutation through HTTP.
        try {
            BlockMutationResponse response = transport.request(shard.shardId(),
                    MeshNodeEndpoints.BLOCK_MUTATE, request, BlockMutationResponse.class,
                    Duration.ofMillis(Math.max(requestTimeout.toMillis(),
                            config.persistentTransportBlockMutationTimeoutMillis)));
            sharedCacheClient.mutationCompleted(shard, request, response);
            return response;
        } catch (TimeoutException e) {
            throw new IOException("persistent block mutation outcome uncertain for shard "
                    + shard.shardId() + "; refusing HTTP replay", e);
        }
    }

    @Override
    public BlockEntityResponse blockEntity(ShardRoute shard, BlockEntityRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.BLOCK_ENTITY, request, BlockEntityResponse.class,
                () -> fallback.blockEntity(shard, request));
    }

    @Override
    public BlockEntityUpdateResponse updateBlockEntity(ShardRoute shard, BlockEntityUpdateRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.BLOCK_ENTITY_UPDATE, request, BlockEntityUpdateResponse.class,
                () -> fallback.updateBlockEntity(shard, request));
    }

    @Override
    public WorkstationActionResponse workstationAction(ShardRoute shard, WorkstationActionRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.WORKSTATION_ACTION, request, WorkstationActionResponse.class,
                () -> fallback.workstationAction(shard, request));
    }

    @Override
    public EntityStreamResponse entitiesNear(ShardRoute shard, EntityStreamRequest request) throws IOException, InterruptedException {
        if (!config.persistentTransportUseForStreamingQueries) {
            return fallback.entitiesNear(shard, request);
        }
        return persistentOrHttp(shard, MeshNodeEndpoints.ENTITIES_NEAR, request, EntityStreamResponse.class,
                () -> fallback.entitiesNear(shard, request));
    }

    @Override
    public EntityInteractionResponse interactEntity(ShardRoute shard, EntityInteractionRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.ENTITY_INTERACT, request, EntityInteractionResponse.class,
                () -> fallback.interactEntity(shard, request));
    }

    @Override
    public EntityTransferResponse importEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.ENTITY_IMPORT, request, EntityTransferResponse.class,
                () -> fallback.importEntity(shard, request));
    }

    @Override
    public EntityTransferResponse exportEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.ENTITY_EXPORT, request, EntityTransferResponse.class,
                () -> fallback.exportEntity(shard, request));
    }

    @Override
    public PlayerStreamResponse playersNear(ShardRoute shard, PlayerStreamRequest request) throws IOException, InterruptedException {
        if (!config.persistentTransportUseForStreamingQueries) {
            return fallback.playersNear(shard, request);
        }
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYERS_NEAR, request, PlayerStreamResponse.class,
                () -> fallback.playersNear(shard, request));
    }

    @Override
    public PlayerDamageResponse damagePlayer(ShardRoute shard, PlayerDamageRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_DAMAGE, request, PlayerDamageResponse.class,
                () -> fallback.damagePlayer(shard, request));
    }

    @Override
    public PlayerRespawnResponse respawnPlayer(ShardRoute shard, PlayerRespawnRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_RESPAWN, request, PlayerRespawnResponse.class,
                () -> fallback.respawnPlayer(shard, request));
    }

    @Override
    public PlayerCommandResponse commandPlayer(ShardRoute shard, PlayerCommandRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_COMMAND, request, PlayerCommandResponse.class,
                () -> fallback.commandPlayer(shard, request));
    }

    @Override
    public BackendPlayerSessionOpenResponse openBackendPlayerSession(ShardRoute shard, BackendPlayerSessionOpenRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_OPEN, request, BackendPlayerSessionOpenResponse.class,
                () -> fallback.openBackendPlayerSession(shard, request));
    }

    @Override
    public BackendPlayerSessionStatusResponse backendPlayerSessionStatus(ShardRoute shard, BackendPlayerSessionStatusRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_STATUS, request, BackendPlayerSessionStatusResponse.class,
                () -> fallback.backendPlayerSessionStatus(shard, request));
    }

    @Override
    public BackendPlayerInventoryResponse backendPlayerInventory(ShardRoute shard, BackendPlayerInventoryRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY, request, BackendPlayerInventoryResponse.class,
                () -> fallback.backendPlayerInventory(shard, request));
    }

    @Override
    public BackendPlayerStateResponse backendPlayerState(ShardRoute shard, BackendPlayerStateRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_STATE, request, BackendPlayerStateResponse.class,
                () -> fallback.backendPlayerState(shard, request));
    }

    @Override
    public Ack activateBackendPlayerSession(ShardRoute shard, BackendPlayerSessionActivateRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_ACTIVATE, request, Ack.class,
                () -> fallback.activateBackendPlayerSession(shard, request));
    }

    @Override
    public Ack teleportBackendPlayerSession(ShardRoute shard, BackendPlayerTeleportRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_TELEPORT, request, Ack.class,
                () -> fallback.teleportBackendPlayerSession(shard, request));
    }

    @Override
    public Ack closeBackendPlayerSession(ShardRoute shard, BackendPlayerSessionCloseRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_BACKEND_CLOSE, request, Ack.class,
                () -> fallback.closeBackendPlayerSession(shard, request));
    }

    @Override
    public PlayerFoodResponse consumeFood(ShardRoute shard, PlayerFoodRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PLAYER_FOOD, request, PlayerFoodResponse.class,
                () -> fallback.consumeFood(shard, request));
    }


    @Override
    public PortalResolveResponse resolvePortal(ShardRoute shard, PortalResolveRequest request) throws IOException, InterruptedException {
        return persistentOrHttp(shard, MeshNodeEndpoints.PORTAL_RESOLVE, request, PortalResolveResponse.class,
                () -> fallback.resolvePortal(shard, request));
    }

    @Override
    public boolean health(ShardRoute shard, Duration timeout) {
        return fallback.health(shard, timeout);
    }

    @Override
    public void close() {
        fireAndForget.shutdownNow();
        fallback.close();
    }

    private <T> T persistentOrHttp(ShardRoute shard,
                                   String operation,
                                   Object body,
                                   Class<T> responseType,
                                   FallbackCall<T> fallbackCall) throws IOException, InterruptedException {
        if (canUsePersistent(shard)) {
            try {
                return transport.request(shard.shardId(), operation, body, responseType, requestTimeout);
            } catch (TimeoutException | IOException e) {
                if (!config.persistentTransportRequestReplyFallbackToHttp) {
                    if (e instanceof IOException io) throw io;
                    throw new IOException("persistent request timed out: " + shard.shardId() + " " + operation, e);
                }
                System.err.printf("[gateway] persistent %s %s failed, falling back to HTTP: %s%n",
                        shard.shardId(), operation, e.getMessage());
            }
        }
        return fallbackCall.call();
    }

    private void persistentFireAndForget(ShardRoute shard, String operation, Object body, Runnable fallbackCall) {
        fireAndForget.submit(() -> {
            if (canUsePersistent(shard)) {
                try {
                    transport.request(shard.shardId(), operation, body, Ack.class, requestTimeout);
                    return;
                } catch (Exception e) {
                    if (!config.persistentTransportRequestReplyFallbackToHttp) {
                        System.err.printf("[gateway] persistent fire-and-forget %s %s failed: %s%n",
                                shard.shardId(), operation, e.getMessage());
                        return;
                    }
                    System.err.printf("[gateway] persistent fire-and-forget %s %s failed, falling back to HTTP: %s%n",
                            shard.shardId(), operation, e.getMessage());
                }
            }
            fallbackCall.run();
        });
    }

    private boolean canUsePersistent(ShardRoute shard) {
        return config.persistentTransportRequestReplyEnabled
                && transport != null
                && shard != null
                && transport.hasSession(shard.shardId());
    }

    @FunctionalInterface
    private interface FallbackCall<T> {
    public T call() throws IOException, InterruptedException;
    }
}
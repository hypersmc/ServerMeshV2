package com.servermesh.nodeapi;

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

import java.io.IOException;
import java.time.Duration;

/**
 * Gateway-facing mesh node contract. Version 0.2.6.13 implements this with
 * strict mTLS request/reply, native binary chunk sockets and STATUS health.
 * No HTTP adapters or fallback paths are shipped in the runtime.
 */
public interface MeshNodeClient extends AutoCloseable {
    int invalidateShard(String shardId);

    /** Optional targeted cache invalidation for Paper-originated live changes. */
    default void invalidateChunk(String shardId, String dimension, int chunkX, int chunkZ) {
        // Old adapters without caching need no action.
    }

    ChunkSnapshot chunkSnapshot(ShardRoute shard, int chunkX, int chunkZ) throws IOException, InterruptedException;

    void prewarm(ShardRoute shard, PrewarmChunksRequest request);

    void promote(ShardRoute shard, AuthorityUpdateRequest request);

    void demote(ShardRoute shard, AuthorityUpdateRequest request);

    void input(ShardRoute shard, PlayerInputFrame frame);

    Ack preparePlayerImport(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException;

    Ack promotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException;

    Ack demotePlayer(ShardRoute shard, PlayerAuthorityRequest request) throws IOException, InterruptedException;

    void shadowPlayer(ShardRoute shard, PlayerShadowUpdateRequest request);

    BlockMutationResponse mutateBlock(ShardRoute shard, BlockMutationRequest request) throws IOException, InterruptedException;

    BlockEntityResponse blockEntity(ShardRoute shard, BlockEntityRequest request) throws IOException, InterruptedException;

    BlockEntityUpdateResponse updateBlockEntity(ShardRoute shard, BlockEntityUpdateRequest request) throws IOException, InterruptedException;

    WorkstationActionResponse workstationAction(ShardRoute shard, WorkstationActionRequest request) throws IOException, InterruptedException;

    EntityStreamResponse entitiesNear(ShardRoute shard, EntityStreamRequest request) throws IOException, InterruptedException;

    EntityInteractionResponse interactEntity(ShardRoute shard, EntityInteractionRequest request) throws IOException, InterruptedException;

    EntityTransferResponse importEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException;

    EntityTransferResponse exportEntity(ShardRoute shard, EntityTransferRequest request) throws IOException, InterruptedException;

    PlayerStreamResponse playersNear(ShardRoute shard, PlayerStreamRequest request) throws IOException, InterruptedException;

    PlayerDamageResponse damagePlayer(ShardRoute shard, PlayerDamageRequest request) throws IOException, InterruptedException;

    PlayerCommandResponse commandPlayer(ShardRoute shard, PlayerCommandRequest request) throws IOException, InterruptedException;

    BackendPlayerSessionOpenResponse openBackendPlayerSession(ShardRoute shard, BackendPlayerSessionOpenRequest request) throws IOException, InterruptedException;

    BackendPlayerSessionStatusResponse backendPlayerSessionStatus(ShardRoute shard, BackendPlayerSessionStatusRequest request) throws IOException, InterruptedException;

    BackendPlayerInventoryResponse backendPlayerInventory(ShardRoute shard, BackendPlayerInventoryRequest request) throws IOException, InterruptedException;

    BackendPlayerStateResponse backendPlayerState(ShardRoute shard, BackendPlayerStateRequest request) throws IOException, InterruptedException;

    Ack activateBackendPlayerSession(ShardRoute shard, BackendPlayerSessionActivateRequest request) throws IOException, InterruptedException;

    Ack teleportBackendPlayerSession(ShardRoute shard, BackendPlayerTeleportRequest request) throws IOException, InterruptedException;

    Ack closeBackendPlayerSession(ShardRoute shard, BackendPlayerSessionCloseRequest request) throws IOException, InterruptedException;

    PlayerFoodResponse consumeFood(ShardRoute shard, PlayerFoodRequest request) throws IOException, InterruptedException;

    PlayerRespawnResponse respawnPlayer(ShardRoute shard, PlayerRespawnRequest request) throws IOException, InterruptedException;

    PortalResolveResponse resolvePortal(ShardRoute shard, PortalResolveRequest request) throws IOException, InterruptedException;

    default com.servermesh.common.world.WorldEnvironmentSnapshot worldEnvironment(ShardRoute shard)
            throws IOException, InterruptedException {
        throw new IOException("world environment operation unsupported");
    }

    default Ack applyWorldEnvironment(ShardRoute shard, com.servermesh.common.world.WorldEnvironmentSnapshot state)
            throws IOException, InterruptedException {
        throw new IOException("world environment operation unsupported");
    }

    boolean health(ShardRoute shard, Duration timeout);

    @Override
    default void close() {
        // Optional for transports that do not hold resources.
    }
}
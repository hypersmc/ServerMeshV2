package com.servermesh.paper.http;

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
import com.servermesh.common.player.PlayerDebugResponse;
import com.servermesh.common.player.PlayerInputFrame;
import com.servermesh.common.player.PlayerRespawnRequest;
import com.servermesh.common.player.PlayerRespawnResponse;
import com.servermesh.common.player.PlayerShadowUpdateRequest;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotRequest;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.nodeapi.MeshNodeEndpoints;

import java.util.Map;

/**
 * Registers the Paper adapter HTTP contract without keeping endpoint wiring in the plugin
 * lifecycle class. Endpoint implementations still live in domain services behind Actions.
 */
public final class PaperHttpRouteRegistrar {
    public interface Actions {
        Map<String, Object> healthPayload();
        PlayerDebugResponse debugPlayers();
        ChunkSnapshot chunkSnapshot(ChunkSnapshotRequest request) throws Exception;
        Ack prewarmChunks(PrewarmChunksRequest request) throws Exception;
        BlockMutationResponse mutateBlock(BlockMutationRequest request) throws Exception;
        BlockEntityResponse blockEntity(BlockEntityRequest request) throws Exception;
        BlockEntityUpdateResponse updateBlockEntity(BlockEntityUpdateRequest request) throws Exception;
        WorkstationActionResponse workstationAction(WorkstationActionRequest request) throws Exception;
        EntityStreamResponse entitiesNear(EntityStreamRequest request) throws Exception;
        EntityInteractionResponse interactEntity(EntityInteractionRequest request) throws Exception;
        EntityTransferResponse importEntity(EntityTransferRequest request) throws Exception;
        EntityTransferResponse exportEntity(EntityTransferRequest request) throws Exception;
        PlayerStreamResponse playersNear(PlayerStreamRequest request) throws Exception;
        Ack preparePlayerImport(PlayerAuthorityRequest request) throws Exception;
        Ack promotePlayer(PlayerAuthorityRequest request) throws Exception;
        Ack demotePlayer(PlayerAuthorityRequest request) throws Exception;
        Ack shadowPlayer(PlayerShadowUpdateRequest request) throws Exception;
        Ack inputPlayer(PlayerInputFrame frame) throws Exception;
        PlayerDamageResponse damagePlayer(PlayerDamageRequest request) throws Exception;
        PlayerCommandResponse commandPlayer(PlayerCommandRequest request) throws Exception;
        BackendPlayerSessionOpenResponse openBackendPlayerSession(BackendPlayerSessionOpenRequest request) throws Exception;
        BackendPlayerSessionStatusResponse backendPlayerSessionStatus(BackendPlayerSessionStatusRequest request) throws Exception;
        BackendPlayerInventoryResponse backendPlayerInventory(BackendPlayerInventoryRequest request) throws Exception;
        BackendPlayerStateResponse backendPlayerState(BackendPlayerStateRequest request) throws Exception;
        Ack activateBackendPlayerSession(BackendPlayerSessionActivateRequest request) throws Exception;
        Ack teleportBackendPlayerSession(BackendPlayerTeleportRequest request) throws Exception;
        Ack closeBackendPlayerSession(BackendPlayerSessionCloseRequest request) throws Exception;
        PlayerFoodResponse consumeFood(PlayerFoodRequest request) throws Exception;
        PlayerRespawnResponse respawnPlayer(PlayerRespawnRequest request) throws Exception;
        PortalResolveResponse resolvePortal(PortalResolveRequest request) throws Exception;
        Ack compatibilityPromote(AuthorityUpdateRequest request) throws Exception;
        Ack compatibilityDemote(AuthorityUpdateRequest request) throws Exception;
    }

    private final PaperMeshHttpServer http;
    private final Actions actions;

    public PaperHttpRouteRegistrar(PaperMeshHttpServer http, Actions actions) {
        this.http = http;
        this.actions = actions;
    }

    public void register() {
        http.get(MeshNodeEndpoints.HEALTH, ctx -> ctx.json(actions.healthPayload()));
        http.get(MeshNodeEndpoints.DEBUG_PLAYERS, ctx -> ctx.json(actions.debugPlayers()));

        http.post(MeshNodeEndpoints.CHUNK_SNAPSHOT, ctx -> {
            try {
                ctx.json(actions.chunkSnapshot(ctx.jsonBody(ChunkSnapshotRequest.class)));
            } catch (IllegalArgumentException e) {
                ctx.jsonStatus(404, Ack.fail(e.getMessage()));
            }
        });
        // Binary serialization/compression happen on the HTTP executor,
        // after chunk data has been captured safely on the Paper thread.
        http.post(MeshNodeEndpoints.CHUNK_SNAPSHOT_BINARY, ctx -> {
            try {
                ctx.binaryChunkSnapshot(actions.chunkSnapshot(ctx.jsonBody(ChunkSnapshotRequest.class)));
            } catch (IllegalArgumentException e) {
                ctx.jsonStatus(404, Ack.fail(e.getMessage()));
            }
        });
        http.post(MeshNodeEndpoints.PREWARM_CHUNKS, ctx -> ctx.json(actions.prewarmChunks(ctx.jsonBody(PrewarmChunksRequest.class))));

        http.post(MeshNodeEndpoints.BLOCK_MUTATE, ctx -> {
            BlockMutationResponse response = actions.mutateBlock(ctx.jsonBody(BlockMutationRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.BLOCK_ENTITY, ctx -> {
            BlockEntityResponse response = actions.blockEntity(ctx.jsonBody(BlockEntityRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(404, response);
        });

        http.post(MeshNodeEndpoints.BLOCK_ENTITY_UPDATE, ctx -> {
            BlockEntityUpdateResponse response = actions.updateBlockEntity(ctx.jsonBody(BlockEntityUpdateRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.WORKSTATION_ACTION, ctx -> {
            WorkstationActionResponse response = actions.workstationAction(ctx.jsonBody(WorkstationActionRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.ENTITIES_NEAR, ctx -> ctx.json(actions.entitiesNear(ctx.jsonBody(EntityStreamRequest.class))));

        http.post(MeshNodeEndpoints.ENTITY_INTERACT, ctx -> {
            EntityInteractionResponse response = actions.interactEntity(ctx.jsonBody(EntityInteractionRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.ENTITY_IMPORT, ctx -> {
            EntityTransferResponse response = actions.importEntity(ctx.jsonBody(EntityTransferRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.ENTITY_EXPORT, ctx -> {
            EntityTransferResponse response = actions.exportEntity(ctx.jsonBody(EntityTransferRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(404, response);
        });

        http.post(MeshNodeEndpoints.PLAYERS_NEAR, ctx -> ctx.json(actions.playersNear(ctx.jsonBody(PlayerStreamRequest.class))));

        http.post(MeshNodeEndpoints.PLAYER_PREPARE_IMPORT, ctx -> {
            Ack response = actions.preparePlayerImport(ctx.jsonBody(PlayerAuthorityRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_PROMOTE, ctx -> {
            Ack response = actions.promotePlayer(ctx.jsonBody(PlayerAuthorityRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_DEMOTE, ctx -> ctx.json(actions.demotePlayer(ctx.jsonBody(PlayerAuthorityRequest.class))));
        http.post(MeshNodeEndpoints.PLAYER_SHADOW, ctx -> ctx.json(actions.shadowPlayer(ctx.jsonBody(PlayerShadowUpdateRequest.class))));

        http.post(MeshNodeEndpoints.INPUT_PLAYER, ctx -> {
            Ack response = actions.inputPlayer(ctx.jsonBody(PlayerInputFrame.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_DAMAGE, ctx -> {
            PlayerDamageResponse response = actions.damagePlayer(ctx.jsonBody(PlayerDamageRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_COMMAND, ctx -> {
            PlayerCommandResponse response = actions.commandPlayer(ctx.jsonBody(PlayerCommandRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_OPEN, ctx -> {
            BackendPlayerSessionOpenResponse response = actions.openBackendPlayerSession(ctx.jsonBody(BackendPlayerSessionOpenRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_STATUS, ctx -> {
            BackendPlayerSessionStatusResponse response = actions.backendPlayerSessionStatus(ctx.jsonBody(BackendPlayerSessionStatusRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(404, response);
        });


        http.post(MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY, ctx -> {
            BackendPlayerInventoryResponse response = actions.backendPlayerInventory(ctx.jsonBody(BackendPlayerInventoryRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_STATE, ctx -> {
            BackendPlayerStateResponse response = actions.backendPlayerState(ctx.jsonBody(BackendPlayerStateRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_ACTIVATE, ctx -> {
            Ack response = actions.activateBackendPlayerSession(ctx.jsonBody(BackendPlayerSessionActivateRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_TELEPORT, ctx -> {
            Ack response = actions.teleportBackendPlayerSession(ctx.jsonBody(BackendPlayerTeleportRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_BACKEND_CLOSE, ctx -> {
            Ack response = actions.closeBackendPlayerSession(ctx.jsonBody(BackendPlayerSessionCloseRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_FOOD, ctx -> {
            PlayerFoodResponse response = actions.consumeFood(ctx.jsonBody(PlayerFoodRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_RESPAWN, ctx -> {
            PlayerRespawnResponse response = actions.respawnPlayer(ctx.jsonBody(PlayerRespawnRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PORTAL_RESOLVE, ctx -> {
            PortalResolveResponse response = actions.resolvePortal(ctx.jsonBody(PortalResolveRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.AUTHORITY_PROMOTE, ctx -> ctx.json(actions.compatibilityPromote(ctx.jsonBody(AuthorityUpdateRequest.class))));
        http.post(MeshNodeEndpoints.AUTHORITY_DEMOTE, ctx -> ctx.json(actions.compatibilityDemote(ctx.jsonBody(AuthorityUpdateRequest.class))));
    }
}

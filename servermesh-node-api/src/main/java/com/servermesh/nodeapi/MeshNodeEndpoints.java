package com.servermesh.nodeapi;

/**
 * Stable logical names for ServerMesh operations on the authenticated mTLS
 * persistent control channel. The leading-slash values are protocol IDs,
 * not HTTP paths or exposed web endpoints.
 */
public final class MeshNodeEndpoints {
    private MeshNodeEndpoints() {}

    public static final String HEALTH = "/health";
    public static final String WORLD_ENVIRONMENT_GET = "/world/environment/get";
    public static final String WORLD_ENVIRONMENT_APPLY = "/world/environment/apply";
    public static final String CHUNK_SNAPSHOT = "/chunkSnapshot";
    public static final String PREWARM_CHUNKS = "/prewarmChunks";
    public static final String AUTHORITY_PROMOTE = "/authority/promote";
    public static final String AUTHORITY_DEMOTE = "/authority/demote";
    public static final String INPUT_PLAYER = "/input/player";
    public static final String PLAYER_PREPARE_IMPORT = "/player/prepareImport";
    public static final String PLAYER_PROMOTE = "/player/promote";
    public static final String PLAYER_DEMOTE = "/player/demote";
    public static final String PLAYER_SHADOW = "/player/shadow";
    public static final String PLAYER_DAMAGE = "/player/damage";
    public static final String PLAYER_COMMAND = "/player/command";
    public static final String PLAYER_BACKEND_OPEN = "/player/backend/open";
    public static final String PLAYER_BACKEND_STATUS = "/player/backend/status";
    public static final String PLAYER_BACKEND_INVENTORY = "/player/backend/inventory";
    public static final String PLAYER_BACKEND_STATE = "/player/backend/state";
    public static final String PLAYER_BACKEND_ACTIVATE = "/player/backend/activate";
    public static final String PLAYER_BACKEND_TELEPORT = "/player/backend/teleport";
    public static final String PLAYER_BACKEND_CLOSE = "/player/backend/close";
    public static final String PLAYER_FOOD = "/player/food";
    public static final String PLAYER_RESPAWN = "/player/respawn";
    public static final String PORTAL_RESOLVE = "/portal/resolve";
    public static final String BLOCK_MUTATE = "/block/mutate";
    public static final String BLOCK_ENTITY = "/block/entity";
    public static final String BLOCK_ENTITY_UPDATE = "/block/entity/update";
    public static final String WORKSTATION_ACTION = "/workstation/action";
    public static final String ENTITIES_NEAR = "/entities/near";
    public static final String ENTITY_INTERACT = "/entity/interact";
    public static final String ENTITY_IMPORT = "/entity/import";
    public static final String ENTITY_EXPORT = "/entity/export";
    public static final String PLAYERS_NEAR = "/players/near";
    public static final String DEBUG_PLAYERS = "/debug/players";

    /** Persistent shard -> gateway push operation for live block updates. */
    public static final String BLOCK_DELTA = "/block/delta";

    /** Persistent shard -> gateway push operation for live block entity updates. */
    public static final String BLOCK_ENTITY_DELTA = "/block/entityDelta";

    /** Persistent shard -> gateway push operation for live entity updates. */
    public static final String ENTITY_DELTA = "/entity/delta";
}
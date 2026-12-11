package com.servermesh.paper.http;

import com.fasterxml.jackson.databind.JsonNode;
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
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.node.MeshNodeStatus;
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
import com.servermesh.common.world.WorldIdentity;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import com.servermesh.paper.backend.BackendPlayerSessionService;
import com.servermesh.paper.block.BlockMutationService;
import com.servermesh.paper.blockentity.PaperBlockEntityService;
import com.servermesh.paper.chunk.PaperChunkSnapshotService;
import com.servermesh.paper.command.PaperConsoleCommandBridge;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.entity.PaperEntityService;
import com.servermesh.paper.live.PaperLiveDeltaService;
import com.servermesh.paper.player.PaperPlayerAuthorityService;
import com.servermesh.paper.portal.PaperPortalService;
import com.servermesh.paper.workstation.WorkstationActionService;

import org.bukkit.World;
import org.bukkit.GameRule;
import com.servermesh.common.world.WorldEnvironmentSnapshot;
import org.bukkit.Bukkit;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Transport-neutral action facade for the authenticated TCP Paper adapter node API.
 */
public final class PaperNodeActionService implements PaperNodeActions {
    private volatile WorldIdentity worldIdentity;
    private final ObjectMapper mapper;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final SyncRunner syncRunner;
    private final ChunkToucher chunkToucher;
    private final IntSupplier simulationTicketCount;
    private final PaperChunkSnapshotService chunkSnapshots;
    private final PaperBlockEntityService blockEntities;
    private final WorkstationActionService workstationActions;
    private final BlockMutationService blockMutations;
    private final PaperPlayerAuthorityService players;
    private final BackendPlayerSessionService backendPlayers;
    private final PaperEntityService entities;
    private final PaperLiveDeltaService liveDeltas;
    private final PaperPortalService portals;
    private final Map<UUID, Long> lastCommandSequence = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerCommandResponse> lastCommandResponse = new ConcurrentHashMap<>();

    public PaperNodeActionService(
            ObjectMapper mapper,
            Supplier<PaperNodeConfig> configSupplier,
            Supplier<World> worldSupplier,
            SyncRunner syncRunner,
            ChunkToucher chunkToucher,
            IntSupplier simulationTicketCount,
            PaperChunkSnapshotService chunkSnapshots,
            PaperBlockEntityService blockEntities,
            WorkstationActionService workstationActions,
            BlockMutationService blockMutations,
            PaperPlayerAuthorityService players,
            BackendPlayerSessionService backendPlayers,
            PaperEntityService entities,
            PaperLiveDeltaService liveDeltas,
            PaperPortalService portals
    ) {
        this.mapper = mapper;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.syncRunner = syncRunner;
        this.chunkToucher = chunkToucher;
        this.simulationTicketCount = simulationTicketCount;
        this.chunkSnapshots = chunkSnapshots;
        this.blockEntities = blockEntities;
        this.workstationActions = workstationActions;
        this.blockMutations = blockMutations;
        this.players = players;
        this.backendPlayers = backendPlayers;
        this.entities = entities;
        this.liveDeltas = liveDeltas;
        this.portals = portals;
    }

    /**
     * Called on the Bukkit main thread at startup and periodically thereafter.
     * A persistent-transport worker only reads the resulting immutable snapshot.
     */
    public void refreshWorldIdentity() {
        try {
            World loaded = world();
            String generator = loaded.getGenerator() == null
                    ? "vanilla" : loaded.getGenerator().getClass().getName();
            List<String> datapacks = Bukkit.getDatapackManager().getEnabledPacks().stream()
                    .map(pack -> pack.getName()).sorted().distinct().toList();
            WorldIdentity next = new WorldIdentity(
                    Bukkit.getMinecraftVersion(), config().dimension,
                    loaded.getEnvironment().name(), loaded.getSeed(), loaded.getMinHeight(), loaded.getMaxHeight(),
                    generator, datapacks);
            if (!next.equals(worldIdentity)) {
                System.out.printf("[paper-adapter] loaded world identity shard=%s version=%s dimension=%s environment=%s seed=%d buildHeight=%d..%d generator=%s datapacks=%s%n",
                        config().shardId, next.minecraftVersion(), next.dimension(), next.environment(),
                        next.seed(), next.minY(), next.maxY(), next.generator(), next.enabledDatapacks());
            }
            worldIdentity = next;
        } catch (RuntimeException e) {
            // Never keep advertising a previously valid identity if the world
            // unloads or its metadata can no longer be observed.
            if (worldIdentity != null) {
                System.err.printf("[paper-adapter] loaded world identity unavailable shard=%s: %s%n",
                        config().shardId, e.getMessage());
            }
            worldIdentity = null;
        }
    }

    public MeshNodeStatus buildStatusSnapshot() {
        PaperNodeConfig config = config();
        List<MeshEntitySnapshot> entitySnapshots = List.of();
        return new MeshNodeStatus(
                config.shardId,
                config.dimension,
                "paper-adapter",
                Instant.now().toString(),
                players.authorityCount(),
                players.shadowCount(),
                players.preparedCount(),
                0,
                0,
                entities.trackedEntityCount(),
                chunkSnapshots.cacheEntries(),
                chunkSnapshots.cacheHits(),
                chunkSnapshots.cacheMisses(),
                chunkSnapshots.dirtyInvalidations(),
                players.authoritySnapshots(),
                players.shadowSnapshots(),
                players.preparedSnapshots(),
                entitySnapshots,
                worldIdentity
        );
    }

    public Object handlePersistentRequest(String operation, JsonNode body) throws Exception {
        return switch (operation) {
            case MeshNodeEndpoints.WORLD_ENVIRONMENT_GET -> runSync(this::captureWorldEnvironment);
            case MeshNodeEndpoints.WORLD_ENVIRONMENT_APPLY -> runSync(() ->
                    applyWorldEnvironment(mapper.treeToValue(body, WorldEnvironmentSnapshot.class)));
            case MeshNodeEndpoints.PREWARM_CHUNKS -> prewarmChunks(mapper.treeToValue(body, PrewarmChunksRequest.class));
            case MeshNodeEndpoints.BLOCK_MUTATE -> mutateBlock(mapper.treeToValue(body, BlockMutationRequest.class));
            case MeshNodeEndpoints.PLAYER_PREPARE_IMPORT -> preparePlayerImport(mapper.treeToValue(body, PlayerAuthorityRequest.class));
            case MeshNodeEndpoints.PLAYER_PROMOTE -> promotePlayer(mapper.treeToValue(body, PlayerAuthorityRequest.class));
            case MeshNodeEndpoints.PLAYER_DEMOTE -> {
                demotePlayer(mapper.treeToValue(body, PlayerAuthorityRequest.class));
                yield Ack.ok("player authority demoted on Paper shard " + config().shardId);
            }
            case MeshNodeEndpoints.PLAYER_SHADOW -> {
                shadowPlayer(mapper.treeToValue(body, PlayerShadowUpdateRequest.class));
                yield Ack.ok("shadow updated on Paper shard " + config().shardId);
            }
            case MeshNodeEndpoints.AUTHORITY_PROMOTE -> compatibilityPromote(mapper.treeToValue(body, AuthorityUpdateRequest.class));
            case MeshNodeEndpoints.AUTHORITY_DEMOTE -> compatibilityDemote(mapper.treeToValue(body, AuthorityUpdateRequest.class));
            case MeshNodeEndpoints.INPUT_PLAYER -> inputPlayer(mapper.treeToValue(body, PlayerInputFrame.class));
            case MeshNodeEndpoints.PLAYER_DAMAGE -> damagePlayer(mapper.treeToValue(body, PlayerDamageRequest.class));
            case MeshNodeEndpoints.PLAYER_COMMAND -> commandPlayer(mapper.treeToValue(body, PlayerCommandRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_OPEN -> openBackendPlayerSession(mapper.treeToValue(body, BackendPlayerSessionOpenRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_STATUS -> backendPlayerSessionStatus(mapper.treeToValue(body, BackendPlayerSessionStatusRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY -> backendPlayerInventory(mapper.treeToValue(body, BackendPlayerInventoryRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_STATE -> backendPlayerState(mapper.treeToValue(body, BackendPlayerStateRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_ACTIVATE -> activateBackendPlayerSession(mapper.treeToValue(body, BackendPlayerSessionActivateRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_TELEPORT -> teleportBackendPlayerSession(mapper.treeToValue(body, BackendPlayerTeleportRequest.class));
            case MeshNodeEndpoints.PLAYER_BACKEND_CLOSE -> closeBackendPlayerSession(mapper.treeToValue(body, BackendPlayerSessionCloseRequest.class));
            case MeshNodeEndpoints.PLAYER_FOOD -> consumeFood(mapper.treeToValue(body, PlayerFoodRequest.class));
            case MeshNodeEndpoints.PLAYER_RESPAWN -> respawnPlayer(mapper.treeToValue(body, PlayerRespawnRequest.class));
            case MeshNodeEndpoints.PORTAL_RESOLVE -> runSync(() -> resolvePortal(mapper.treeToValue(body, PortalResolveRequest.class)));
            case MeshNodeEndpoints.BLOCK_ENTITY -> runSync(() -> blockEntity(mapper.treeToValue(body, BlockEntityRequest.class)));
            case MeshNodeEndpoints.BLOCK_ENTITY_UPDATE -> runSync(() -> updateBlockEntity(mapper.treeToValue(body, BlockEntityUpdateRequest.class)));
            case MeshNodeEndpoints.WORKSTATION_ACTION -> runSync(() -> workstationAction(mapper.treeToValue(body, WorkstationActionRequest.class)));
            case MeshNodeEndpoints.ENTITY_INTERACT -> runSync(() -> interactEntity(mapper.treeToValue(body, EntityInteractionRequest.class)));
            case MeshNodeEndpoints.ENTITY_IMPORT -> runSync(() -> importEntity(mapper.treeToValue(body, EntityTransferRequest.class)));
            case MeshNodeEndpoints.ENTITY_EXPORT -> runSync(() -> exportEntity(mapper.treeToValue(body, EntityTransferRequest.class)));
            case MeshNodeEndpoints.PLAYERS_NEAR -> playersNear(mapper.treeToValue(body, PlayerStreamRequest.class));
            case MeshNodeEndpoints.ENTITIES_NEAR -> runSync(() -> entitiesNear(mapper.treeToValue(body, EntityStreamRequest.class)));
            default -> throw new IllegalArgumentException("unsupported persistent operation: " + operation);
        };
    }

    private WorldEnvironmentSnapshot captureWorldEnvironment() {
        World w = world();
        return new WorldEnvironmentSnapshot(config().dimension, w.getFullTime(),
                Boolean.TRUE.equals(w.getGameRuleValue(GameRule.DO_DAYLIGHT_CYCLE)),
                Boolean.TRUE.equals(w.getGameRuleValue(GameRule.DO_WEATHER_CYCLE)),
                w.hasStorm(), w.isThundering(), Math.max(0, w.getWeatherDuration()),
                Math.max(0, w.getThunderDuration()), Math.max(0, w.getClearWeatherDuration()));
    }

    private Ack applyWorldEnvironment(WorldEnvironmentSnapshot desired) {
        if (desired == null || !desired.dimension().equals(config().dimension))
            return Ack.fail("world environment dimension mismatch");
        World w = world();
        if (!java.util.Objects.equals(w.getGameRuleValue(GameRule.DO_DAYLIGHT_CYCLE), desired.daylightCycle()))
            w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, desired.daylightCycle());
        if (!java.util.Objects.equals(w.getGameRuleValue(GameRule.DO_WEATHER_CYCLE), desired.weatherCycle()))
            w.setGameRule(GameRule.DO_WEATHER_CYCLE, desired.weatherCycle());
        if (desired.needsTimeCorrection(w.getFullTime())) w.setFullTime(desired.fullTime());
        boolean weatherChanged = w.hasStorm() != desired.storm() || w.isThundering() != desired.thunder();
        if (w.hasStorm() != desired.storm()) w.setStorm(desired.storm());
        if (w.isThundering() != desired.thunder()) w.setThundering(desired.thunder());
        // Bukkit resets duration when changing weather; restore the source timers last.
        if (weatherChanged || WorldEnvironmentSnapshot.timerDiffers(w.getWeatherDuration(), desired.weatherDuration()))
            w.setWeatherDuration(desired.weatherDuration());
        if (weatherChanged || WorldEnvironmentSnapshot.timerDiffers(w.getThunderDuration(), desired.thunderDuration()))
            w.setThunderDuration(desired.thunderDuration());
        if (weatherChanged || WorldEnvironmentSnapshot.timerDiffers(w.getClearWeatherDuration(), desired.clearWeatherDuration()))
            w.setClearWeatherDuration(desired.clearWeatherDuration());
        if (w.hasStorm() != desired.storm() || w.isThundering() != desired.thunder())
            return Ack.fail("weather change was rejected by Paper");
        return Ack.ok("world environment synchronized");
    }

    @Override
    public Map<String, Object> healthPayload() {
        PaperNodeConfig config = config();
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("ok", true);
        health.put("backend", "paper");
        health.put("shardId", config.shardId);
        health.put("world", config.worldName);
        health.put("dimension", config.dimension);
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("minX", config.bounds.minX());
        bounds.put("maxX", config.bounds.maxX());
        bounds.put("minZ", config.bounds.minZ());
        bounds.put("maxZ", config.bounds.maxZ());
        bounds.put("overlapChunks", config.overlapChunks);
        health.put("bounds", bounds);
        health.put("time", Instant.now().toString());
        health.put("authorityPlayers", players.authorityCount());
        health.put("shadowPlayers", players.shadowCount());
        health.put("preparedPlayers", players.preparedCount());
        health.put("entities", entities.trackedEntityCount());
        health.put("chunkCacheEntries", chunkSnapshots.cacheEntries());
        health.put("chunkCacheHits", chunkSnapshots.cacheHits());
        health.put("chunkCacheMisses", chunkSnapshots.cacheMisses());
        health.put("chunkCacheDirtyInvalidations", chunkSnapshots.dirtyInvalidations());
        health.put("liveBlockDeltas", config.liveBlockDeltasEnabled);
        health.put("blockDeltaSequence", liveDeltas.blockDeltaSequence());
        health.put("blockEntityDeltaSequence", liveDeltas.blockEntityDeltaSequence());
        health.put("simulationChunkTickets", simulationTicketCount.getAsInt());
        health.put("simulationChunkTicketsEnabled", config.simulationChunkTicketsEnabled);
        health.put("liveEntityDeltas", config.liveEntityDeltasEnabled);
        health.put("entityDeltaSequence", entities.sequence());
        health.put("liveEntityDeltaTracked", entities.liveTrackedCount());
        health.put("playerCommandConsoleProxyAllowedRoots", config.commandConsoleProxyAllowedRoots);
        health.put("backendPlayerSessionsEnabled", config.backendPlayerSessionsEnabled);
        health.put("backendPlayerOnlineModeCompatible", !org.bukkit.Bukkit.getOnlineMode());
        health.put("backendPlayerPendingTickets", backendPlayers.pendingTicketCount());
        health.put("backendPlayerAdmitted", backendPlayers.admittedCount());
        health.put("backendPlayerActive", backendPlayers.activeCount());
        health.put("backendPlayerStandby", backendPlayers.standbyCount());
        health.put("backendPlayerControlling", backendPlayers.controllingCount());
        return health;
    }

    @Override
    public PlayerDebugResponse debugPlayers() {
        return players.debugPlayers();
    }

    @Override
    public ChunkSnapshot chunkSnapshot(ChunkSnapshotRequest request) throws Exception {
        PaperNodeConfig config = config();
        if (!config.ownsChunkWithOverlap(request.chunkX(), request.chunkZ())) {
            throw new IllegalArgumentException("chunk is outside shard bounds: " + request.chunkX() + "," + request.chunkZ());
        }
        return runSync(() -> chunkSnapshots.makeChunkSnapshot(request.chunkX(), request.chunkZ()));
    }

    /**
     * Native TCP two-stage capture: ownership and all live Bukkit reads stay
     * on the Paper sync runner. Completion performs only immutable-snapshot
     * palette scanning on the bounded encoding worker.
     */
    public PaperChunkSnapshotService.PreparedNativeChunk prepareNativeChunk(
            ChunkSnapshotRequest request) throws Exception {
        PaperNodeConfig config = config();
        if (!config.ownsChunkWithOverlap(request.chunkX(), request.chunkZ())) {
            throw new IllegalArgumentException("chunk is outside shard bounds: "
                    + request.chunkX() + "," + request.chunkZ());
        }
        return runSync(() -> chunkSnapshots.prepareNativeChunk(request.chunkX(), request.chunkZ()));
    }

    public ChunkSnapshot completeNativeChunk(PaperChunkSnapshotService.PreparedNativeChunk captured) {
        return chunkSnapshots.completeNativeChunk(captured);
    }

    @Override
    public Ack prewarmChunks(PrewarmChunksRequest request) throws Exception {
        PaperNodeConfig config = config();
        int loaded = runSync(() -> {
            int centerChunkX = Math.floorDiv((int) Math.floor(request.centerX()), 16);
            int centerChunkZ = Math.floorDiv((int) Math.floor(request.centerZ()), 16);
            int count = 0;
            World world = world();
            for (int cx = centerChunkX - request.radiusChunks(); cx <= centerChunkX + request.radiusChunks(); cx++) {
                for (int cz = centerChunkZ - request.radiusChunks(); cz <= centerChunkZ + request.radiusChunks(); cz++) {
                    if (!config.ownsChunkWithOverlap(cx, cz)) continue;
                    if (config.loadChunksOnDemand) {
                        world.loadChunk(cx, cz, true);
                    }
                    touchChunk(cx, cz, "prewarm");
                    if (config.prewarmBuildsSnapshotCache) {
                        chunkSnapshots.makeChunkSnapshot(cx, cz);
                    }
                    count++;
                }
            }
            return count;
        });
        return Ack.ok("prewarmed " + loaded + " candidate Paper chunks on " + config.shardId);
    }

    @Override
    public Ack compatibilityPromote(AuthorityUpdateRequest request) {
        if (request != null && request.playerId() != null) {
            clearCommandReplay(request.playerId());
        }
        return players.compatibilityPromote(request);
    }

    @Override
    public Ack compatibilityDemote(AuthorityUpdateRequest request) {
        if (request != null && request.playerId() != null) {
            clearCommandReplay(request.playerId());
        }
        return players.compatibilityDemote(request);
    }

    @Override
    public BlockEntityResponse blockEntity(BlockEntityRequest request) throws Exception {
        return runSync(() -> blockEntities.blockEntity(request));
    }

    @Override
    public BlockEntityUpdateResponse updateBlockEntity(BlockEntityUpdateRequest request) throws Exception {
        return runSync(() -> blockEntities.updateBlockEntity(request));
    }

    @Override
    public WorkstationActionResponse workstationAction(WorkstationActionRequest request) throws Exception {
        return runSync(() -> workstationActions.workstationAction(request));
    }

    @Override
    public BlockMutationResponse mutateBlock(BlockMutationRequest request) throws Exception {
        return runSync(() -> blockMutations.mutate(request));
    }

    @Override
    public EntityStreamResponse entitiesNear(EntityStreamRequest request) throws Exception {
        return runSync(() -> entities.entitiesNear(request));
    }

    @Override
    public EntityInteractionResponse interactEntity(EntityInteractionRequest request) throws Exception {
        return runSync(() -> entities.interactEntity(request));
    }

    @Override
    public EntityTransferResponse importEntity(EntityTransferRequest request) throws Exception {
        return runSync(() -> entities.importEntity(request));
    }

    @Override
    public EntityTransferResponse exportEntity(EntityTransferRequest request) throws Exception {
        return runSync(() -> entities.exportEntity(request));
    }

    @Override
    public PlayerStreamResponse playersNear(PlayerStreamRequest request) throws Exception {
        return runSync(() -> players.playersNear(request));
    }

    @Override
    public Ack preparePlayerImport(PlayerAuthorityRequest request) {
        return players.preparePlayerImport(request);
    }

    @Override
    public Ack promotePlayer(PlayerAuthorityRequest request) {
        if (request != null && request.playerId() != null) {
            clearCommandReplay(request.playerId());
        }
        return players.promotePlayer(request);
    }

    @Override
    public Ack demotePlayer(PlayerAuthorityRequest request) {
        if (request != null && request.playerId() != null) {
            clearCommandReplay(request.playerId());
        }
        return players.demotePlayer(request);
    }

    @Override
    public Ack shadowPlayer(PlayerShadowUpdateRequest request) {
        return players.shadowPlayer(request);
    }

    @Override
    public Ack inputPlayer(PlayerInputFrame frame) {
        return players.inputPlayer(frame);
    }

    @Override
    public PlayerDamageResponse damagePlayer(PlayerDamageRequest request) throws Exception {
        return runSync(() -> players.damagePlayer(request));
    }

    @Override
    public PlayerCommandResponse commandPlayer(PlayerCommandRequest request) throws Exception {
        return runSync(() -> {
            PaperNodeConfig config = config();
            if (request == null || request.playerId() == null) {
                return PlayerCommandResponse.fail("missing player id");
            }
            if (!players.hasAuthority(request.playerId())) {
                return PlayerCommandResponse.fail("player is not authoritative on Paper shard " + config.shardId);
            }
            long previousSequence = lastCommandSequence.getOrDefault(request.playerId(), Long.MIN_VALUE);
            if (request.sequence() == previousSequence) {
                PlayerCommandResponse previous = lastCommandResponse.get(request.playerId());
                if (previous != null) {
                    System.out.printf("[paper-adapter] mesh command replay player=%s shard=%s sequence=%d outputMessages=%d%n",
                            request.username(), config.shardId, request.sequence(), previous.output().size());
                    return previous;
                }
            } else if (request.sequence() < previousSequence) {
                return PlayerCommandResponse.fail("stale command ignored on Paper shard " + config.shardId);
            }
            String command = request.command() == null ? "" : request.command().trim();
            while (command.startsWith("/")) {
                command = command.substring(1).trim();
            }
            if (command.isBlank()) {
                return PlayerCommandResponse.fail("empty command");
            }
            if (command.length() > 256) {
                return PlayerCommandResponse.fail("command is longer than 256 characters");
            }
            String commandRoot = commandRoot(command);
            if (!config.commandConsoleProxyAllowedRoots.contains(commandRoot)) {
                return PlayerCommandResponse.fail("command /" + commandRoot
                        + " is not allowed through the Paper console proxy on shard " + config.shardId);
            }
            String username = request.username() == null || request.username().isBlank()
                    ? request.playerId().toString()
                    : request.username();
            PaperConsoleCommandBridge.DispatchResult dispatch = PaperConsoleCommandBridge.dispatch(command, username);
            PlayerCommandResponse response = dispatch.response();
            System.out.printf("[paper-adapter] mesh command player=%s shard=%s command=/%s dispatched=%s sender=native-feedback outputMessages=%d elapsed=%dms%n",
                    username, config.shardId, command, response.dispatched(), response.output().size(), dispatch.elapsedMillis());
            lastCommandSequence.put(request.playerId(), request.sequence());
            lastCommandResponse.put(request.playerId(), response);
            return response;
        });
    }

    @Override
    public BackendPlayerSessionOpenResponse openBackendPlayerSession(BackendPlayerSessionOpenRequest request) throws Exception {
        return runSync(() -> backendPlayers.open(request));
    }

    @Override
    public BackendPlayerSessionStatusResponse backendPlayerSessionStatus(BackendPlayerSessionStatusRequest request) throws Exception {
        return runSync(() -> backendPlayers.status(request));
    }


    @Override
    public BackendPlayerInventoryResponse backendPlayerInventory(BackendPlayerInventoryRequest request) throws Exception {
        return runSync(() -> backendPlayers.inventory(request));
    }

    @Override
    public BackendPlayerStateResponse backendPlayerState(BackendPlayerStateRequest request) throws Exception {
        return runSync(() -> backendPlayers.state(request));
    }

    @Override
    public Ack activateBackendPlayerSession(BackendPlayerSessionActivateRequest request) throws Exception {
        return runSync(() -> backendPlayers.activate(request));
    }

    @Override
    public Ack teleportBackendPlayerSession(BackendPlayerTeleportRequest request) throws Exception {
        return runSync(() -> backendPlayers.teleport(request));
    }

    @Override
    public Ack closeBackendPlayerSession(BackendPlayerSessionCloseRequest request) throws Exception {
        return runSync(() -> backendPlayers.close(request));
    }

    private void clearCommandReplay(UUID playerId) {
        lastCommandSequence.remove(playerId);
        lastCommandResponse.remove(playerId);
    }

    private static String commandRoot(String command) {
        String root = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        int space = root.indexOf(' ');
        if (space >= 0) root = root.substring(0, space);
        int namespace = root.indexOf(':');
        if (namespace >= 0 && namespace + 1 < root.length()) root = root.substring(namespace + 1);
        return root;
    }

    @Override
    public PlayerFoodResponse consumeFood(PlayerFoodRequest request) throws Exception {
        return runSync(() -> players.consumeFood(request));
    }

    @Override
    public PlayerRespawnResponse respawnPlayer(PlayerRespawnRequest request) throws Exception {
        return runSync(() -> players.respawnPlayer(request));
    }

    @Override
    public PortalResolveResponse resolvePortal(PortalResolveRequest request) throws Exception {
        return runSync(() -> portals.resolve(request));
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private void touchChunk(int chunkX, int chunkZ, String reason) {
        if (chunkToucher != null) {
            chunkToucher.touch(chunkX, chunkZ, reason);
        }
    }

    private <T> T runSync(ThrowingSupplier<T> supplier) throws Exception {
        return syncRunner.run(supplier);
    }

    @FunctionalInterface
    public interface SyncRunner {
        <T> T run(ThrowingSupplier<T> supplier) throws Exception;
    }

    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }
}

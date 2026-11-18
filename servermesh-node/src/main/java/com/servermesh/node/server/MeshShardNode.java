package com.servermesh.node.server;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.ServerMeshBuild;
import com.servermesh.common.entity.EntityInteractionRequest;
import com.servermesh.common.entity.EntityInteractionResponse;
import com.servermesh.common.entity.EntityStreamRequest;
import com.servermesh.common.entity.EntityStreamResponse;
import com.servermesh.common.entity.EntityTransferRequest;
import com.servermesh.common.entity.EntityTransferResponse;
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.node.MeshNodeStatus;
import com.servermesh.common.player.AuthorityUpdateRequest;
import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.player.PlayerAuthorityRequest;
import com.servermesh.common.player.PlayerDamageRequest;
import com.servermesh.common.player.PlayerDamageResponse;
import com.servermesh.common.player.PlayerCommandRequest;
import com.servermesh.common.player.PlayerCommandResponse;
import com.servermesh.common.player.PlayerFoodRequest;
import com.servermesh.common.player.PlayerFoodResponse;
import com.servermesh.common.player.PlayerDebugResponse;
import com.servermesh.common.player.PlayerInputFrame;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerRespawnRequest;
import com.servermesh.common.player.PlayerRespawnResponse;
import com.servermesh.common.player.PlayerShadowUpdateRequest;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.world.BlockLayer;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkKey;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotRequest;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.node.config.NodeConfig;
import com.servermesh.node.http.MeshHttpServer;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import com.servermesh.nodeapi.transport.PersistentNodeStatusClient;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class MeshShardNode {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final NodeConfig config;
    private final Map<Long, ChunkSnapshot> warmedChunks = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerRecord> authorityPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerRecord> shadowPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerRecord> preparedPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInputSequence = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlayerDamageAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastFoodSequence = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerFoodResponse> lastFoodResponse = new ConcurrentHashMap<>();
    private final Map<BlockPos, String> blockOverrides = new ConcurrentHashMap<>();
    private final Map<String, MutableMeshEntity> meshEntities = new ConcurrentHashMap<>();
    private PersistentNodeStatusClient persistentTransport;

    private record BlockPos(int x, int y, int z) {}

    private record PlayerRecord(
            UUID playerId,
            String username,
            PlayerPose pose,
            long sequence,
            String dimension,
            boolean onGround,
            String authorityShardId,
            double health,
            int food,
            boolean alive,
            long updatedAtMillis,
            String state
    ) {
    public static PlayerRecord fromSnapshot(PlayerSnapshot snapshot, String state) {
            String username = snapshot.username() == null || snapshot.username().isBlank()
                    ? snapshot.playerId().toString()
                    : snapshot.username();
            return new PlayerRecord(
                    snapshot.playerId(),
                    username,
                    snapshot.pose(),
                    snapshot.sequence(),
                    snapshot.dimension(),
                    snapshot.onGround(),
                    snapshot.authorityShardId(),
                    clampHealth(snapshot.health()),
                    clampFood(snapshot.food()),
                    snapshot.alive() && snapshot.health() > 0.0D,
                    System.currentTimeMillis(),
                    state
            );
        }

    public PlayerRecord withInput(PlayerInputFrame frame, String authorityShardId) {
            return new PlayerRecord(
                    playerId,
                    username,
                    frame.pose(),
                    frame.sequence(),
                    frame.dimension(),
                    frame.onGround(),
                    authorityShardId,
                    health,
                    food,
                    alive,
                    System.currentTimeMillis(),
                    state
            );
        }

    public PlayerRecord withState(String nextState) {
            return new PlayerRecord(playerId, username, pose, sequence, dimension, onGround, authorityShardId, health, food, alive, System.currentTimeMillis(), nextState);
        }

    public PlayerRecord withFood(int nutrition) {
            int nextFood = clampFood(food + Math.max(0, nutrition));
            return new PlayerRecord(playerId, username, pose, sequence + 1L, dimension, onGround, authorityShardId,
                    health, nextFood, alive, System.currentTimeMillis(), "authority-food-consumed");
        }

    public PlayerRecord withDamage(double damage) {
            if (!alive) {
                return this;
            }
            double nextHealth = clampHealth(health - Math.max(0.0D, damage));
            boolean nextAlive = nextHealth > 0.0D;
            return new PlayerRecord(
                    playerId,
                    username,
                    pose,
                    sequence,
                    dimension,
                    onGround,
                    authorityShardId,
                    nextHealth,
                    food,
                    nextAlive,
                    System.currentTimeMillis(),
                    nextAlive ? state : "dead"
            );
        }

    public PlayerRecord withRespawn(PlayerRespawnRequest request, String authorityShardId) {
            double nextHealth = clampHealth(request.health());
            if (nextHealth <= 0.0D) {
                nextHealth = 20.0D;
            }
            int nextFood = clampFood(request.food());
            PlayerPose nextPose = request.respawnPose() == null ? pose : request.respawnPose();
            long nextSequence = Math.max(sequence + 1L, request.sequence());
            return new PlayerRecord(
                    playerId,
                    username,
                    nextPose,
                    nextSequence,
                    request.dimension(),
                    true,
                    authorityShardId,
                    nextHealth,
                    nextFood,
                    true,
                    System.currentTimeMillis(),
                    "authority-respawned"
            );
        }

    public MeshPlayerSnapshot snapshot(String storedOnShardId) {
            return new MeshPlayerSnapshot(
                    playerId,
                    username,
                    sequence,
                    dimension,
                    pose,
                    onGround,
                    authorityShardId,
                    storedOnShardId,
                    state,
                    health,
                    food,
                    alive,
                    updatedAtMillis
            );
        }

        private static double clampHealth(double value) {
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                return 20.0D;
            }
            return Math.max(0.0D, Math.min(20.0D, value));
        }

        private static int clampFood(int value) {
            return Math.max(0, Math.min(20, value));
        }
    }

    private MeshShardNode(NodeConfig config) {
        this.config = config;
        for (MeshEntitySnapshot snapshot : ensureDemoEntities(config)) {
            meshEntities.put(snapshot.entityId(), MutableMeshEntity.from(snapshot));
        }
    }

    public static void main(String[] args) throws Exception {
        NodeConfig config = loadConfig();
        System.out.printf("[node] ServerMeshV2 build version=%s shard=%s%n", ServerMeshBuild.version(), config.shardId);
        MeshShardNode node = new MeshShardNode(config);
        node.start();
    }

    private void start() throws Exception {
        MeshHttpServer http = new MeshHttpServer(new InetSocketAddress(config.host, config.controlPort), MAPPER);

        http.get(MeshNodeEndpoints.HEALTH, ctx -> ctx.json(Map.of(
                "ok", true,
                "version", ServerMeshBuild.version(),
                "shardId", config.shardId,
                "time", Instant.now().toString(),
                "authorityPlayers", authorityPlayers.size(),
                "shadowPlayers", shadowPlayers.size(),
                "preparedPlayers", preparedPlayers.size(),
                "warmedChunks", warmedChunks.size(),
                "blockOverrides", blockOverrides.size(),
                "entities", meshEntities.size()
        )));

        http.get(MeshNodeEndpoints.DEBUG_PLAYERS, ctx -> ctx.json(new PlayerDebugResponse(
                config.shardId,
                playerSnapshots(authorityPlayers),
                playerSnapshots(shadowPlayers),
                playerSnapshots(preparedPlayers)
        )));

        http.post(MeshNodeEndpoints.PLAYERS_NEAR, ctx -> {
            PlayerStreamRequest request = ctx.jsonBody(PlayerStreamRequest.class);
            double radiusSq = request.radiusBlocks() * request.radiusBlocks();
            Map<UUID, MeshPlayerSnapshot> nearby = new java.util.LinkedHashMap<>();

            // Prefer authoritative copies when this shard has both authority and a
            // stale shadow/prepared record for the same UUID.
            authorityPlayers.values().stream()
                    .map(record -> record.snapshot(config.shardId))
                    .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                            request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                    .forEach(snapshot -> nearby.put(snapshot.playerId(), snapshot));

            if (request.includeShadows()) {
                shadowPlayers.values().stream()
                        .map(record -> record.snapshot(config.shardId))
                        .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                                request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                        .forEach(snapshot -> nearby.putIfAbsent(snapshot.playerId(), snapshot));
            }

            ctx.json(new PlayerStreamResponse(config.shardId, config.dimension, List.copyOf(nearby.values())));
        });

        http.post(MeshNodeEndpoints.CHUNK_SNAPSHOT, ctx -> {
            ChunkSnapshotRequest request = ctx.jsonBody(ChunkSnapshotRequest.class);
            ChunkKey key = new ChunkKey(request.chunkX(), request.chunkZ());
            if (!ownsChunkWithOverlap(request.chunkX(), request.chunkZ())) {
                ctx.jsonStatus(404, Ack.fail("chunk is outside shard bounds: " + request.chunkX() + "," + request.chunkZ()));
                return;
            }
            ctx.json(warmedChunks.computeIfAbsent(key.packed(), ignored -> makeChunkSnapshot(request.chunkX(), request.chunkZ())));
        });

        http.post(MeshNodeEndpoints.PREWARM_CHUNKS, ctx -> {
            PrewarmChunksRequest request = ctx.jsonBody(PrewarmChunksRequest.class);
            int centerChunkX = Math.floorDiv((int) Math.floor(request.centerX()), 16);
            int centerChunkZ = Math.floorDiv((int) Math.floor(request.centerZ()), 16);
            int loaded = 0;
            for (int cx = centerChunkX - request.radiusChunks(); cx <= centerChunkX + request.radiusChunks(); cx++) {
                for (int cz = centerChunkZ - request.radiusChunks(); cz <= centerChunkZ + request.radiusChunks(); cz++) {
                    if (!ownsChunkWithOverlap(cx, cz)) continue;
                    int snapshotChunkX = cx;
                    int snapshotChunkZ = cz;
                    ChunkKey key = new ChunkKey(snapshotChunkX, snapshotChunkZ);
                    warmedChunks.computeIfAbsent(key.packed(), ignored -> makeChunkSnapshot(snapshotChunkX, snapshotChunkZ));
                    loaded++;
                }
            }
            ctx.json(Ack.ok("prewarmed " + loaded + " candidate chunks on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.PLAYER_PREPARE_IMPORT, ctx -> {
            PlayerAuthorityRequest request = ctx.jsonBody(PlayerAuthorityRequest.class);
            Ack validation = validatePlayerAuthorityRequest(request, true);
            if (!validation.ok()) {
                ctx.jsonStatus(409, validation);
                return;
            }
            PlayerRecord record = PlayerRecord.fromSnapshot(request.snapshot(), "prepared");
            preparedPlayers.put(request.playerId(), record);
            shadowPlayers.put(request.playerId(), record.withState("shadow-prepared"));
            System.out.printf("[%s] prepared player authority import for %s from %s transfer=%s (%s)%n",
                    config.shardId, request.playerId(), request.sourceShardId(), request.transferId(), request.reason());
            ctx.json(Ack.ok("prepared player import on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.PLAYER_PROMOTE, ctx -> {
            PlayerAuthorityRequest request = ctx.jsonBody(PlayerAuthorityRequest.class);
            Ack validation = validatePlayerAuthorityRequest(request, true);
            if (!validation.ok()) {
                ctx.jsonStatus(409, validation);
                return;
            }
            PlayerRecord prepared = preparedPlayers.remove(request.playerId());
            PlayerRecord record = prepared == null
                    ? PlayerRecord.fromSnapshot(request.snapshot(), "authority")
                    : prepared.withState("authority");
            authorityPlayers.put(request.playerId(), record);
            shadowPlayers.remove(request.playerId());
            lastInputSequence.put(request.playerId(), request.snapshot().sequence());
            clearFoodReplay(request.playerId());
            System.out.printf("[%s] promoted player authority for %s user=%s seq=%d at %.2f %.2f %.2f transfer=%s (%s)%n",
                    config.shardId, request.playerId(), record.username(), record.sequence(),
                    record.pose().x(), record.pose().y(), record.pose().z(), request.transferId(), request.reason());
            ctx.json(Ack.ok("player authority promoted on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.PLAYER_DEMOTE, ctx -> {
            PlayerAuthorityRequest request = ctx.jsonBody(PlayerAuthorityRequest.class);
            authorityPlayers.remove(request.playerId());
            lastInputSequence.remove(request.playerId());
            preparedPlayers.remove(request.playerId());
            clearFoodReplay(request.playerId());
            if (request.snapshot() != null) {
                shadowPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(request.snapshot(), "shadow-after-demote"));
            }
            System.out.printf("[%s] demoted player authority for %s -> shadow target=%s transfer=%s (%s)%n",
                    config.shardId, request.playerId(), request.targetShardId(), request.transferId(), request.reason());
            ctx.json(Ack.ok("player authority demoted on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.PLAYER_SHADOW, ctx -> {
            PlayerShadowUpdateRequest request = ctx.jsonBody(PlayerShadowUpdateRequest.class);
            if (request.playerId() == null) {
                ctx.jsonStatus(400, Ack.fail("missing player id"));
                return;
            }
            if (request.remove()) {
                shadowPlayers.remove(request.playerId());
                preparedPlayers.remove(request.playerId());
                clearFoodReplay(request.playerId());
                System.out.printf("[%s] removed shadow player %s from source=%s (%s)%n",
                        config.shardId, request.playerId(), request.sourceShardId(), request.reason());
                ctx.json(Ack.ok("shadow removed on " + config.shardId));
                return;
            }
            if (request.snapshot() == null) {
                ctx.jsonStatus(400, Ack.fail("missing player snapshot"));
                return;
            }
            if (authorityPlayers.containsKey(request.playerId())) {
                ctx.json(Ack.ok("ignored shadow because player is authoritative on " + config.shardId));
                return;
            }
            PlayerRecord record = PlayerRecord.fromSnapshot(request.snapshot(), "shadow");
            shadowPlayers.put(request.playerId(), record);
            ctx.json(Ack.ok("shadow updated on " + config.shardId + " seq=" + record.sequence()));
        });

        // Compatibility endpoints kept for older gateway builds. New builds use /player/* above.
        http.post(MeshNodeEndpoints.AUTHORITY_PROMOTE, ctx -> {
            AuthorityUpdateRequest request = ctx.jsonBody(AuthorityUpdateRequest.class);
            PlayerSnapshot snapshot = new PlayerSnapshot(
                    request.playerId(),
                    request.playerId().toString(),
                    0L,
                    request.pose(),
                    true,
                    config.shardId,
                    20.0D,
                    20,
                    true,
                    System.currentTimeMillis()
            );
            authorityPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(snapshot, "authority-compat"));
            lastInputSequence.put(request.playerId(), 0L);
            clearFoodReplay(request.playerId());
            System.out.printf("[%s] promote authority for %s at %.2f %.2f %.2f (%s)%n",
                    config.shardId, request.playerId(), request.pose().x(), request.pose().y(), request.pose().z(), request.reason());
            ctx.json(Ack.ok("promoted on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.AUTHORITY_DEMOTE, ctx -> {
            AuthorityUpdateRequest request = ctx.jsonBody(AuthorityUpdateRequest.class);
            authorityPlayers.remove(request.playerId());
            lastInputSequence.remove(request.playerId());
            clearFoodReplay(request.playerId());
            System.out.printf("[%s] demote authority for %s (%s)%n", config.shardId, request.playerId(), request.reason());
            ctx.json(Ack.ok("demoted on " + config.shardId));
        });

        http.post(MeshNodeEndpoints.INPUT_PLAYER, ctx -> {
            PlayerInputFrame frame = ctx.jsonBody(PlayerInputFrame.class);
            PlayerRecord current = authorityPlayers.get(frame.playerId());
            if (current == null) {
                ctx.jsonStatus(409, Ack.fail("player is not authoritative on " + config.shardId));
                return;
            }
            if (!current.alive()) {
                ctx.jsonStatus(409, Ack.fail("player is dead on " + config.shardId));
                return;
            }
            long last = lastInputSequence.getOrDefault(frame.playerId(), 0L);
            if (frame.sequence() < last) {
                ctx.json(Ack.ok("stale input ignored by " + config.shardId + " seq=" + frame.sequence() + " last=" + last));
                return;
            }
            lastInputSequence.put(frame.playerId(), frame.sequence());
            authorityPlayers.put(frame.playerId(), current.withInput(frame, config.shardId));
            ctx.json(Ack.ok("input accepted by " + config.shardId + " seq=" + frame.sequence()));
        });

        http.post(MeshNodeEndpoints.PLAYER_RESPAWN, ctx -> {
            PlayerRespawnRequest request = ctx.jsonBody(PlayerRespawnRequest.class);
            if (request == null || request.playerId() == null) {
                ctx.jsonStatus(400, PlayerRespawnResponse.fail("missing player id"));
                return;
            }
            PlayerRecord current = authorityPlayers.get(request.playerId());
            if (current == null) {
                ctx.jsonStatus(409, PlayerRespawnResponse.fail("player is not authoritative on " + config.shardId));
                return;
            }
            PlayerRecord updated = current.withRespawn(request, config.shardId);
            authorityPlayers.put(request.playerId(), updated);
            lastInputSequence.put(request.playerId(), updated.sequence());
            lastPlayerDamageAt.remove(request.playerId());
            clearFoodReplay(request.playerId());
            shadowPlayers.remove(request.playerId());
            preparedPlayers.remove(request.playerId());
            System.out.printf("[%s] player %s respawned at %.2f %.2f %.2f health=%.1f food=%d (%s)%n",
                    config.shardId, request.playerId(), updated.pose().x(), updated.pose().y(), updated.pose().z(),
                    updated.health(), updated.food(), request.reason());
            ctx.json(PlayerRespawnResponse.ok("player respawned on " + config.shardId, updated.snapshot(config.shardId)));
        });

        http.post(MeshNodeEndpoints.PLAYER_COMMAND, ctx -> {
            PlayerCommandRequest request = ctx.jsonBody(PlayerCommandRequest.class);
            ctx.json(PlayerCommandResponse.accepted("demo node " + config.shardId + " has no Paper command dispatcher", false));
        });

        http.post(MeshNodeEndpoints.PLAYER_FOOD, ctx -> {
            PlayerFoodResponse response = handlePlayerFood(ctx.jsonBody(PlayerFoodRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PORTAL_RESOLVE, ctx -> {
            PortalResolveResponse response = handlePortalResolve(ctx.jsonBody(PortalResolveRequest.class));
            if (response.ok()) ctx.json(response); else ctx.jsonStatus(409, response);
        });

        http.post(MeshNodeEndpoints.PLAYER_DAMAGE, ctx -> {
            PlayerDamageRequest request = ctx.jsonBody(PlayerDamageRequest.class);
            if (request == null || request.targetId() == null) {
                ctx.jsonStatus(400, PlayerDamageResponse.fail("missing target player id"));
                return;
            }
            PlayerRecord current = authorityPlayers.get(request.targetId());
            if (current == null) {
                ctx.jsonStatus(409, PlayerDamageResponse.fail("target player is not authoritative on " + config.shardId));
                return;
            }
            if (!current.alive()) {
                ctx.json(PlayerDamageResponse.ok("target already dead on " + config.shardId, current.snapshot(config.shardId), true, false, 0.0D, 0.0D, 0.0D, 0L));
                return;
            }

            long now = System.currentTimeMillis();
            long invulnerabilityMillis = Math.max(0L, request.invulnerabilityMillis());
            Long previousDamageAt = lastPlayerDamageAt.get(request.targetId());
            if (previousDamageAt != null && now - previousDamageAt < invulnerabilityMillis) {
                long remaining = invulnerabilityMillis - (now - previousDamageAt);
                ctx.json(PlayerDamageResponse.ok(
                        "target invulnerable on " + config.shardId,
                        current.snapshot(config.shardId),
                        false,
                        false,
                        0.0D,
                        0.0D,
                        0.0D,
                        remaining
                ));
                return;
            }

            PlayerRecord updated = current.withDamage(request.damage());
            authorityPlayers.put(request.targetId(), updated);
            lastPlayerDamageAt.put(request.targetId(), now);

            double horizontal = Math.max(0.0D, request.knockbackHorizontal());
            double vertical = Math.max(0.0D, request.knockbackVertical());
            double dx = updated.pose().x() - request.attackerX();
            double dz = updated.pose().z() - request.attackerZ();
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length < 0.0001D) {
                // Fallback direction if the attacker and target are practically on the same X/Z.
                dx = 1.0D;
                dz = 0.0D;
                length = 1.0D;
            }
            double knockbackX = dx / length * horizontal;
            double knockbackY = vertical;
            double knockbackZ = dz / length * horizontal;

            System.out.printf("[%s] player %s damaged by %s amount=%.1f health=%.1f alive=%s kb=%.2f,%.2f,%.2f (%s)%n",
                    config.shardId, request.targetId(), request.attackerId(), request.damage(), updated.health(), updated.alive(),
                    knockbackX, knockbackY, knockbackZ, request.reason());
            ctx.json(PlayerDamageResponse.ok(
                    "player damage accepted by " + config.shardId,
                    updated.snapshot(config.shardId),
                    !updated.alive(),
                    true,
                    knockbackX,
                    knockbackY,
                    knockbackZ,
                    0L
            ));
        });

        http.post(MeshNodeEndpoints.ENTITIES_NEAR, ctx -> {
            EntityStreamRequest request = ctx.jsonBody(EntityStreamRequest.class);
            long nowMillis = System.currentTimeMillis();
            double radiusSq = request.radiusBlocks() * request.radiusBlocks();
            List<MeshEntitySnapshot> nearby = meshEntities.values().stream()
                    .peek(entity -> entity.updateMotion(config, nowMillis))
                    .map(MutableMeshEntity::snapshot)
                    .filter(entity -> distanceSq(entity.x(), entity.y(), entity.z(), request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                    .toList();
            ctx.json(new EntityStreamResponse(config.shardId, config.dimension, nearby));
        });

        http.post(MeshNodeEndpoints.ENTITY_INTERACT, ctx -> {
            EntityInteractionRequest request = ctx.jsonBody(EntityInteractionRequest.class);
            MutableMeshEntity entity = meshEntities.get(request.entityId());
            if (entity == null) {
                ctx.jsonStatus(404, EntityInteractionResponse.fail("unknown entity: " + request.entityId()));
                return;
            }
            entity.updateMotion(config, System.currentTimeMillis());

            String action = request.action() == null ? "" : request.action();
            if (EntityInteractionRequest.ATTACK.equals(action)) {
                entity.health -= 4.0D;
                entity.interactions++;
                if (entity.health <= 0.0D) {
                    meshEntities.remove(entity.entityId);
                    System.out.printf("[%s] entity %s killed by %s%n", config.shardId, entity.entityId, request.playerId());
                    ctx.json(EntityInteractionResponse.removed("entity removed by " + config.shardId));
                    return;
                }
                entity.customName = entity.baseName + " | hp " + Math.max(0, (int) Math.ceil(entity.health));
                System.out.printf("[%s] entity %s attacked by %s hp=%.1f%n", config.shardId, entity.entityId, request.playerId(), entity.health);
                ctx.json(EntityInteractionResponse.ok("attack accepted by " + config.shardId, entity.snapshot()));
                return;
            }

            if (EntityInteractionRequest.INTERACT.equals(action) || EntityInteractionRequest.INTERACT_AT.equals(action)) {
                entity.interactions++;
                entity.customName = entity.baseName + " | used " + entity.interactions;
                System.out.printf("[%s] entity %s interacted by %s count=%d%n", config.shardId, entity.entityId, request.playerId(), entity.interactions);
                ctx.json(EntityInteractionResponse.ok("interact accepted by " + config.shardId, entity.snapshot()));
                return;
            }

            ctx.jsonStatus(400, EntityInteractionResponse.fail("unknown entity action: " + request.action()));
        });

        http.post(MeshNodeEndpoints.ENTITY_IMPORT, ctx -> {
            EntityTransferRequest request = ctx.jsonBody(EntityTransferRequest.class);
            if (request.snapshot() == null) {
                ctx.jsonStatus(400, EntityTransferResponse.fail("missing entity snapshot"));
                return;
            }
            if (request.entityId() == null || request.entityId().isBlank()) {
                ctx.jsonStatus(400, EntityTransferResponse.fail("missing entity id"));
                return;
            }
            if (request.targetShardId() != null && !request.targetShardId().isBlank() && !config.shardId.equals(request.targetShardId())) {
                ctx.jsonStatus(409, EntityTransferResponse.fail("wrong import target. request=" + request.targetShardId() + " node=" + config.shardId));
                return;
            }
            if (!ownsBlockStrict(request.snapshot().x(), request.snapshot().z())) {
                ctx.jsonStatus(409, EntityTransferResponse.fail("entity position is outside target shard bounds: "
                        + request.snapshot().x() + "," + request.snapshot().z()));
                return;
            }

            long nowMillis = System.currentTimeMillis();
            MeshEntitySnapshot importedSnapshot = retargetSnapshot(request.entityId(), config.shardId, request.snapshot());
            MutableMeshEntity imported = MutableMeshEntity.fromTransferred(importedSnapshot, config, nowMillis);
            MutableMeshEntity previous = meshEntities.putIfAbsent(request.entityId(), imported);
            MeshEntitySnapshot responseSnapshot = previous == null ? imported.snapshot() : previous.snapshot();
            System.out.printf("[%s] imported entity %s from %s transfer=%s (%s)%n",
                    config.shardId, request.entityId(), request.sourceShardId(), request.transferId(), request.reason());
            ctx.json(EntityTransferResponse.ok("imported on " + config.shardId, responseSnapshot));
        });

        http.post(MeshNodeEndpoints.ENTITY_EXPORT, ctx -> {
            EntityTransferRequest request = ctx.jsonBody(EntityTransferRequest.class);
            if (request.entityId() == null || request.entityId().isBlank()) {
                ctx.jsonStatus(400, EntityTransferResponse.fail("missing entity id"));
                return;
            }
            MutableMeshEntity entity = meshEntities.remove(request.entityId());
            if (entity == null) {
                ctx.jsonStatus(404, EntityTransferResponse.fail("unknown entity: " + request.entityId()));
                return;
            }
            entity.updateMotion(config, System.currentTimeMillis());
            MeshEntitySnapshot snapshot = entity.snapshot();
            System.out.printf("[%s] exported entity %s to %s transfer=%s (%s)%n",
                    config.shardId, request.entityId(), request.targetShardId(), request.transferId(), request.reason());
            ctx.json(EntityTransferResponse.ok("exported from " + config.shardId, snapshot));
        });

        http.post(MeshNodeEndpoints.BLOCK_MUTATE, ctx -> {
            BlockMutationRequest request = ctx.jsonBody(BlockMutationRequest.class);
            if (!ownsBlockStrict(request.blockX(), request.blockZ())) {
                ctx.jsonStatus(409, BlockMutationResponse.fail("block is outside shard authority bounds: " + request.blockX() + "," + request.blockZ()));
                return;
            }

            String action = request.action() == null ? "" : request.action();
            BlockPos pos = new BlockPos(request.blockX(), request.y(), request.blockZ());
            if (BlockMutationRequest.BREAK.equals(action)) {
                blockOverrides.put(pos, "minecraft:air");
            } else if (BlockMutationRequest.PLACE.equals(action)) {
                String block = request.block() == null || request.block().isBlank() ? "minecraft:stone" : request.block();
                blockOverrides.put(pos, block);
            } else {
                ctx.jsonStatus(400, BlockMutationResponse.fail("unknown block action: " + request.action()));
                return;
            }

            int chunkX = Math.floorDiv(request.blockX(), 16);
            int chunkZ = Math.floorDiv(request.blockZ(), 16);
            ChunkSnapshot snapshot = makeChunkSnapshot(chunkX, chunkZ);
            warmedChunks.put(new ChunkKey(chunkX, chunkZ).packed(), snapshot);

            System.out.printf("[%s] block %s by %s at %d,%d,%d -> %s%n",
                    config.shardId, action, request.playerId(), request.blockX(), request.y(), request.blockZ(), request.block());
            ctx.json(BlockMutationResponse.ok("block mutation accepted by " + config.shardId, snapshot));
        });

        http.start();
        startPersistentTransport();
        System.out.printf("[node] %s ready at http://%s:%d bounds=%s%n",
                config.shardId, config.host, config.controlPort, config.bounds);
    }



    private Object handlePersistentRequest(String operation, JsonNode body) throws Exception {
        return switch (operation) {
            case MeshNodeEndpoints.PREWARM_CHUNKS -> handlePersistentPrewarm(MAPPER.treeToValue(body, PrewarmChunksRequest.class));
            case MeshNodeEndpoints.BLOCK_MUTATE -> handlePersistentBlockMutation(MAPPER.treeToValue(body, BlockMutationRequest.class));
            case MeshNodeEndpoints.PLAYER_PREPARE_IMPORT -> handlePreparePlayerImport(MAPPER.treeToValue(body, PlayerAuthorityRequest.class));
            case MeshNodeEndpoints.PLAYER_PROMOTE -> handlePromotePlayer(MAPPER.treeToValue(body, PlayerAuthorityRequest.class));
            case MeshNodeEndpoints.PLAYER_DEMOTE -> handleDemotePlayer(MAPPER.treeToValue(body, PlayerAuthorityRequest.class));
            case MeshNodeEndpoints.PLAYER_SHADOW -> handleShadowPlayer(MAPPER.treeToValue(body, PlayerShadowUpdateRequest.class));
            case MeshNodeEndpoints.AUTHORITY_PROMOTE -> handleCompatAuthorityPromote(MAPPER.treeToValue(body, AuthorityUpdateRequest.class));
            case MeshNodeEndpoints.AUTHORITY_DEMOTE -> handleCompatAuthorityDemote(MAPPER.treeToValue(body, AuthorityUpdateRequest.class));
            case MeshNodeEndpoints.INPUT_PLAYER -> handleInputPlayer(MAPPER.treeToValue(body, PlayerInputFrame.class));
            case MeshNodeEndpoints.PLAYER_DAMAGE -> handlePlayerDamage(MAPPER.treeToValue(body, PlayerDamageRequest.class));
            case MeshNodeEndpoints.PLAYER_COMMAND -> PlayerCommandResponse.accepted("demo node " + config.shardId + " has no Paper command dispatcher", false);
            case MeshNodeEndpoints.PLAYER_FOOD -> handlePlayerFood(MAPPER.treeToValue(body, PlayerFoodRequest.class));
            case MeshNodeEndpoints.PLAYER_RESPAWN -> handlePlayerRespawn(MAPPER.treeToValue(body, PlayerRespawnRequest.class));
            case MeshNodeEndpoints.PORTAL_RESOLVE -> handlePortalResolve(MAPPER.treeToValue(body, PortalResolveRequest.class));
            case MeshNodeEndpoints.ENTITY_INTERACT -> handleEntityInteract(MAPPER.treeToValue(body, EntityInteractionRequest.class));
            case MeshNodeEndpoints.ENTITY_IMPORT -> handleEntityImport(MAPPER.treeToValue(body, EntityTransferRequest.class));
            case MeshNodeEndpoints.ENTITY_EXPORT -> handleEntityExport(MAPPER.treeToValue(body, EntityTransferRequest.class));
            case MeshNodeEndpoints.PLAYERS_NEAR -> handlePlayersNear(MAPPER.treeToValue(body, PlayerStreamRequest.class));
            case MeshNodeEndpoints.ENTITIES_NEAR -> handleEntitiesNear(MAPPER.treeToValue(body, EntityStreamRequest.class));
            default -> throw new IllegalArgumentException("unsupported persistent operation: " + operation);
        };
    }

    private Ack handlePersistentPrewarm(PrewarmChunksRequest request) {
        int centerChunkX = Math.floorDiv((int) Math.floor(request.centerX()), 16);
        int centerChunkZ = Math.floorDiv((int) Math.floor(request.centerZ()), 16);
        int loaded = 0;
        for (int cx = centerChunkX - request.radiusChunks(); cx <= centerChunkX + request.radiusChunks(); cx++) {
            for (int cz = centerChunkZ - request.radiusChunks(); cz <= centerChunkZ + request.radiusChunks(); cz++) {
                if (!ownsChunkWithOverlap(cx, cz)) continue;
                int snapshotChunkX = cx;
                int snapshotChunkZ = cz;
                ChunkKey key = new ChunkKey(snapshotChunkX, snapshotChunkZ);
                warmedChunks.computeIfAbsent(key.packed(),
                        ignored -> makeChunkSnapshot(snapshotChunkX, snapshotChunkZ));
                loaded++;
            }
        }
        return Ack.ok("prewarmed " + loaded + " candidate chunks on " + config.shardId);
    }

    private BlockMutationResponse handlePersistentBlockMutation(BlockMutationRequest request) {
        if (!ownsBlockStrict(request.blockX(), request.blockZ())) {
            return BlockMutationResponse.fail("block is outside shard authority bounds: "
                    + request.blockX() + "," + request.blockZ());
        }
        String action = request.action() == null ? "" : request.action();
        BlockPos pos = new BlockPos(request.blockX(), request.y(), request.blockZ());
        if (BlockMutationRequest.BREAK.equals(action)) {
            blockOverrides.put(pos, "minecraft:air");
        } else if (BlockMutationRequest.PLACE.equals(action)) {
            String block = request.block() == null || request.block().isBlank()
                    ? "minecraft:stone" : request.block();
            blockOverrides.put(pos, block);
        } else {
            return BlockMutationResponse.fail("unknown block action: " + request.action());
        }
        int chunkX = Math.floorDiv(request.blockX(), 16);
        int chunkZ = Math.floorDiv(request.blockZ(), 16);
        ChunkSnapshot snapshot = makeChunkSnapshot(chunkX, chunkZ);
        warmedChunks.put(new ChunkKey(chunkX, chunkZ).packed(), snapshot);
        return BlockMutationResponse.ok("block mutation accepted by " + config.shardId, snapshot);
    }

    private PlayerStreamResponse handlePlayersNear(PlayerStreamRequest request) {
        double radiusSq = request.radiusBlocks() * request.radiusBlocks();
        Map<UUID, MeshPlayerSnapshot> nearby = new java.util.LinkedHashMap<>();
        authorityPlayers.values().stream()
                .map(record -> record.snapshot(config.shardId))
                .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                        request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                .forEach(snapshot -> nearby.put(snapshot.playerId(), snapshot));
        if (request.includeShadows()) {
            shadowPlayers.values().stream()
                    .map(record -> record.snapshot(config.shardId))
                    .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                            request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                    .forEach(snapshot -> nearby.putIfAbsent(snapshot.playerId(), snapshot));
        }
        return new PlayerStreamResponse(config.shardId, config.dimension, List.copyOf(nearby.values()));
    }

    private EntityStreamResponse handleEntitiesNear(EntityStreamRequest request) {
        long nowMillis = System.currentTimeMillis();
        double radiusSq = request.radiusBlocks() * request.radiusBlocks();
        List<MeshEntitySnapshot> nearby = meshEntities.values().stream()
                .peek(entity -> entity.updateMotion(config, nowMillis))
                .map(MutableMeshEntity::snapshot)
                .filter(entity -> distanceSq(entity.x(), entity.y(), entity.z(), request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                .toList();
        return new EntityStreamResponse(config.shardId, config.dimension, nearby);
    }

    private Ack handlePreparePlayerImport(PlayerAuthorityRequest request) {
        Ack validation = validatePlayerAuthorityRequest(request, true);
        if (!validation.ok()) return validation;
        PlayerRecord record = PlayerRecord.fromSnapshot(request.snapshot(), "prepared");
        preparedPlayers.put(request.playerId(), record);
        shadowPlayers.put(request.playerId(), record.withState("shadow-prepared"));
        System.out.printf("[%s] prepared player authority import for %s from %s transfer=%s (%s)%n",
                config.shardId, request.playerId(), request.sourceShardId(), request.transferId(), request.reason());
        return Ack.ok("prepared player import on " + config.shardId);
    }

    private Ack handlePromotePlayer(PlayerAuthorityRequest request) {
        Ack validation = validatePlayerAuthorityRequest(request, true);
        if (!validation.ok()) return validation;
        PlayerRecord prepared = preparedPlayers.remove(request.playerId());
        PlayerRecord record = prepared == null
                ? PlayerRecord.fromSnapshot(request.snapshot(), "authority")
                : prepared.withState("authority");
        authorityPlayers.put(request.playerId(), record);
        shadowPlayers.remove(request.playerId());
        lastInputSequence.put(request.playerId(), request.snapshot().sequence());
        clearFoodReplay(request.playerId());
        System.out.printf("[%s] promoted player authority for %s user=%s seq=%d at %.2f %.2f %.2f transfer=%s (%s)%n",
                config.shardId, request.playerId(), record.username(), record.sequence(),
                record.pose().x(), record.pose().y(), record.pose().z(), request.transferId(), request.reason());
        return Ack.ok("player authority promoted on " + config.shardId);
    }

    private Ack handleDemotePlayer(PlayerAuthorityRequest request) {
        authorityPlayers.remove(request.playerId());
        lastInputSequence.remove(request.playerId());
        preparedPlayers.remove(request.playerId());
        clearFoodReplay(request.playerId());
        if (request.snapshot() != null) {
            shadowPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(request.snapshot(), "shadow-after-demote"));
        }
        System.out.printf("[%s] demoted player authority for %s -> shadow target=%s transfer=%s (%s)%n",
                config.shardId, request.playerId(), request.targetShardId(), request.transferId(), request.reason());
        return Ack.ok("player authority demoted on " + config.shardId);
    }

    private Ack handleShadowPlayer(PlayerShadowUpdateRequest request) {
        if (request.playerId() == null) return Ack.fail("missing player id");
        if (request.remove()) {
            shadowPlayers.remove(request.playerId());
            preparedPlayers.remove(request.playerId());
            clearFoodReplay(request.playerId());
            return Ack.ok("shadow removed on " + config.shardId);
        }
        if (request.snapshot() == null) return Ack.fail("missing player snapshot");
        if (authorityPlayers.containsKey(request.playerId())) return Ack.ok("ignored shadow because player is authoritative on " + config.shardId);
        PlayerRecord record = PlayerRecord.fromSnapshot(request.snapshot(), "shadow");
        shadowPlayers.put(request.playerId(), record);
        return Ack.ok("shadow updated on " + config.shardId + " seq=" + record.sequence());
    }

    private Ack handleCompatAuthorityPromote(AuthorityUpdateRequest request) {
        PlayerSnapshot snapshot = new PlayerSnapshot(
                request.playerId(), request.playerId().toString(), 0L, request.pose(), true,
                config.shardId, 20.0D, 20, true, System.currentTimeMillis());
        authorityPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(snapshot, "authority-compat"));
        lastInputSequence.put(request.playerId(), 0L);
        clearFoodReplay(request.playerId());
        return Ack.ok("promoted on " + config.shardId);
    }

    private Ack handleCompatAuthorityDemote(AuthorityUpdateRequest request) {
        authorityPlayers.remove(request.playerId());
        lastInputSequence.remove(request.playerId());
        clearFoodReplay(request.playerId());
        return Ack.ok("demoted on " + config.shardId);
    }

    private Ack handleInputPlayer(PlayerInputFrame frame) {
        PlayerRecord current = authorityPlayers.get(frame.playerId());
        if (current == null) return Ack.fail("player is not authoritative on " + config.shardId);
        if (!current.alive()) return Ack.fail("player is dead on " + config.shardId);
        long last = lastInputSequence.getOrDefault(frame.playerId(), 0L);
        if (frame.sequence() < last) return Ack.ok("stale input ignored by " + config.shardId + " seq=" + frame.sequence() + " last=" + last);
        lastInputSequence.put(frame.playerId(), frame.sequence());
        authorityPlayers.put(frame.playerId(), current.withInput(frame, config.shardId));
        return Ack.ok("input accepted by " + config.shardId + " seq=" + frame.sequence());
    }

    private PlayerRespawnResponse handlePlayerRespawn(PlayerRespawnRequest request) {
        if (request == null || request.playerId() == null) return PlayerRespawnResponse.fail("missing player id");
        PlayerRecord current = authorityPlayers.get(request.playerId());
        if (current == null) return PlayerRespawnResponse.fail("player is not authoritative on " + config.shardId);
        PlayerRecord updated = current.withRespawn(request, config.shardId);
        authorityPlayers.put(request.playerId(), updated);
        lastInputSequence.put(request.playerId(), updated.sequence());
        lastPlayerDamageAt.remove(request.playerId());
        clearFoodReplay(request.playerId());
        shadowPlayers.remove(request.playerId());
        preparedPlayers.remove(request.playerId());
        return PlayerRespawnResponse.ok("player respawned on " + config.shardId, updated.snapshot(config.shardId));
    }

    private PlayerDamageResponse handlePlayerDamage(PlayerDamageRequest request) {
        if (request == null || request.targetId() == null) return PlayerDamageResponse.fail("missing target player id");
        PlayerRecord current = authorityPlayers.get(request.targetId());
        if (current == null) return PlayerDamageResponse.fail("target player is not authoritative on " + config.shardId);
        if (!current.alive()) return PlayerDamageResponse.ok("target already dead on " + config.shardId, current.snapshot(config.shardId), true, false, 0.0D, 0.0D, 0.0D, 0L);

        long now = System.currentTimeMillis();
        long invulnerabilityMillis = Math.max(0L, request.invulnerabilityMillis());
        Long previousDamageAt = lastPlayerDamageAt.get(request.targetId());
        if (previousDamageAt != null && now - previousDamageAt < invulnerabilityMillis) {
            long remaining = invulnerabilityMillis - (now - previousDamageAt);
            return PlayerDamageResponse.ok("target invulnerable on " + config.shardId, current.snapshot(config.shardId), false, false, 0.0D, 0.0D, 0.0D, remaining);
        }

        PlayerRecord updated = current.withDamage(request.damage());
        authorityPlayers.put(request.targetId(), updated);
        lastPlayerDamageAt.put(request.targetId(), now);
        double horizontal = Math.max(0.0D, request.knockbackHorizontal());
        double vertical = Math.max(0.0D, request.knockbackVertical());
        double dx = updated.pose().x() - request.attackerX();
        double dz = updated.pose().z() - request.attackerZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 0.0001D) { dx = 1.0D; dz = 0.0D; length = 1.0D; }
        double knockbackX = dx / length * horizontal;
        double knockbackY = vertical;
        double knockbackZ = dz / length * horizontal;
        return PlayerDamageResponse.ok("player damage accepted by " + config.shardId, updated.snapshot(config.shardId), !updated.alive(), true, knockbackX, knockbackY, knockbackZ, 0L);
    }

    private PlayerFoodResponse handlePlayerFood(PlayerFoodRequest request) {
        if (request == null || request.playerId() == null) return PlayerFoodResponse.fail("missing player id");
        PlayerRecord current = authorityPlayers.get(request.playerId());
        if (current == null) return PlayerFoodResponse.fail("player is not authoritative on " + config.shardId);

        long previousSequence = lastFoodSequence.getOrDefault(request.playerId(), Long.MIN_VALUE);
        if (request.sequence() == previousSequence) {
            PlayerFoodResponse previous = lastFoodResponse.get(request.playerId());
            if (previous != null) return previous;
        } else if (request.sequence() < previousSequence) {
            return PlayerFoodResponse.ok("stale food use ignored on demo node " + config.shardId,
                    current.snapshot(config.shardId), false);
        }

        PlayerFoodResponse response;
        if (!current.alive()) {
            response = PlayerFoodResponse.fail("player is dead on " + config.shardId);
        } else if (current.food() >= 20 && !request.canAlwaysEat()) {
            response = PlayerFoodResponse.ok("food bar already full", current.snapshot(config.shardId), false);
        } else {
            PlayerRecord updated = current.withFood(request.nutrition());
            authorityPlayers.put(request.playerId(), updated);
            response = PlayerFoodResponse.ok("food consumed on demo node " + config.shardId,
                    updated.snapshot(config.shardId), true);
        }
        lastFoodSequence.put(request.playerId(), request.sequence());
        lastFoodResponse.put(request.playerId(), response);
        return response;
    }

    private void clearFoodReplay(UUID playerId) {
        lastFoodSequence.remove(playerId);
        lastFoodResponse.remove(playerId);
    }

    private EntityInteractionResponse handleEntityInteract(EntityInteractionRequest request) {
        MutableMeshEntity entity = meshEntities.get(request.entityId());
        if (entity == null) return EntityInteractionResponse.fail("unknown entity: " + request.entityId());
        entity.updateMotion(config, System.currentTimeMillis());
        String action = request.action() == null ? "" : request.action();
        if (EntityInteractionRequest.ATTACK.equals(action)) {
            entity.health -= 4.0D;
            entity.interactions++;
            if (entity.health <= 0.0D) {
                meshEntities.remove(entity.entityId);
                return EntityInteractionResponse.removed("entity removed by " + config.shardId);
            }
            entity.customName = entity.baseName + " | hp " + Math.max(0, (int) Math.ceil(entity.health));
            return EntityInteractionResponse.ok("attack accepted by " + config.shardId, entity.snapshot());
        }
        if (EntityInteractionRequest.INTERACT.equals(action) || EntityInteractionRequest.INTERACT_AT.equals(action)) {
            entity.interactions++;
            entity.customName = entity.baseName + " | used " + entity.interactions;
            return EntityInteractionResponse.ok("interact accepted by " + config.shardId, entity.snapshot());
        }
        return EntityInteractionResponse.fail("unknown entity action: " + request.action());
    }

    private EntityTransferResponse handleEntityImport(EntityTransferRequest request) {
        if (request.snapshot() == null) return EntityTransferResponse.fail("missing entity snapshot");
        if (request.entityId() == null || request.entityId().isBlank()) return EntityTransferResponse.fail("missing entity id");
        if (request.targetShardId() != null && !request.targetShardId().isBlank() && !config.shardId.equals(request.targetShardId())) {
            return EntityTransferResponse.fail("wrong import target. request=" + request.targetShardId() + " node=" + config.shardId);
        }
        if (!ownsBlockStrict(request.snapshot().x(), request.snapshot().z())) {
            return EntityTransferResponse.fail("entity position is outside target shard bounds: " + request.snapshot().x() + "," + request.snapshot().z());
        }
        long nowMillis = System.currentTimeMillis();
        MeshEntitySnapshot importedSnapshot = retargetSnapshot(request.entityId(), config.shardId, request.snapshot());
        MutableMeshEntity imported = MutableMeshEntity.fromTransferred(importedSnapshot, config, nowMillis);
        MutableMeshEntity previous = meshEntities.putIfAbsent(request.entityId(), imported);
        MeshEntitySnapshot responseSnapshot = previous == null ? imported.snapshot() : previous.snapshot();
        return EntityTransferResponse.ok("imported on " + config.shardId, responseSnapshot);
    }

    private EntityTransferResponse handleEntityExport(EntityTransferRequest request) {
        if (request.entityId() == null || request.entityId().isBlank()) return EntityTransferResponse.fail("missing entity id");
        MutableMeshEntity entity = meshEntities.remove(request.entityId());
        if (entity == null) return EntityTransferResponse.fail("unknown entity: " + request.entityId());
        entity.updateMotion(config, System.currentTimeMillis());
        return EntityTransferResponse.ok("exported from " + config.shardId, entity.snapshot());
    }
    private List<MeshPlayerSnapshot> playerSnapshots(Map<UUID, PlayerRecord> records) {
        return records.values().stream()
                .map(record -> record.snapshot(config.shardId))
                .toList();
    }

    private Ack validatePlayerAuthorityRequest(PlayerAuthorityRequest request, boolean requireTargetOwnership) {
        if (request == null) {
            return Ack.fail("missing request");
        }
        if (request.playerId() == null) {
            return Ack.fail("missing player id");
        }
        if (request.snapshot() == null) {
            return Ack.fail("missing player snapshot");
        }
        if (request.targetShardId() != null && !request.targetShardId().isBlank() && !config.shardId.equals(request.targetShardId())) {
            return Ack.fail("wrong target shard. request=" + request.targetShardId() + " node=" + config.shardId);
        }
        if (requireTargetOwnership && !ownsBlockStrict(request.snapshot().pose().x(), request.snapshot().pose().z())) {
            return Ack.fail("player position outside target shard bounds: "
                    + request.snapshot().pose().x() + "," + request.snapshot().pose().z());
        }
        return Ack.ok("valid");
    }

    private boolean ownsChunkWithOverlap(int chunkX, int chunkZ) {
        if (config.bounds.containsChunkCenter(chunkX, chunkZ)) return true;
        int minChunkX = Math.floorDiv(config.bounds.minX(), 16) - config.overlapChunks;
        int maxChunkX = Math.floorDiv(config.bounds.maxX(), 16) + config.overlapChunks;
        int minChunkZ = Math.floorDiv(config.bounds.minZ(), 16) - config.overlapChunks;
        int maxChunkZ = Math.floorDiv(config.bounds.maxZ(), 16) + config.overlapChunks;
        return chunkX >= minChunkX && chunkX <= maxChunkX && chunkZ >= minChunkZ && chunkZ <= maxChunkZ;
    }

    private boolean ownsBlockStrict(int blockX, int blockZ) {
        return config.bounds.containsBlock(blockX, blockZ);
    }

    private boolean ownsBlockStrict(double blockX, double blockZ) {
        return config.bounds.containsBlock(blockX, blockZ);
    }

    private static double distanceSq(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private void startPersistentTransport() {
        if (!config.persistentTransportEnabled) {
            return;
        }
        persistentTransport = new PersistentNodeStatusClient(
                MAPPER,
                config.shardId,
                "demo-node",
                config.gatewayTransportHost,
                config.gatewayTransportPort,
                config.persistentStatusIntervalMillis,
                this::buildStatusSnapshot,
                this::handlePersistentRequest
        );
        persistentTransport.start();
    }

    private MeshNodeStatus buildStatusSnapshot() {
        long nowMillis = System.currentTimeMillis();
        List<MeshEntitySnapshot> entitySnapshots = meshEntities.values().stream()
                .peek(entity -> entity.updateMotion(config, nowMillis))
                .map(MutableMeshEntity::snapshot)
                .toList();
        return new MeshNodeStatus(
                config.shardId,
                config.dimension,
                "demo-node",
                Instant.now().toString(),
                authorityPlayers.size(),
                shadowPlayers.size(),
                preparedPlayers.size(),
                warmedChunks.size(),
                blockOverrides.size(),
                meshEntities.size(),
                0,
                0L,
                0L,
                0L,
                playerSnapshots(authorityPlayers),
                playerSnapshots(shadowPlayers),
                playerSnapshots(preparedPlayers),
                entitySnapshots
        );
    }

    private static List<MeshEntitySnapshot> ensureDemoEntities(NodeConfig config) {
        if (config.testEntities != null && !config.testEntities.isEmpty()) {
            return config.testEntities.stream()
                    .map(entity -> normalizeEntity(config, entity))
                    .toList();
        }

        double x;
        String type;
        String label;
        if ("east".equalsIgnoreCase(config.shardId)) {
            x = Math.max(8.5D, config.bounds.minX() + 8.5D);
            type = "minecraft:villager";
            label = "east shard villager";
        } else {
            x = Math.min(-8.5D, config.bounds.maxX() - 8.5D);
            type = "minecraft:cow";
            label = config.shardId + " shard cow";
        }
        return List.of(new MeshEntitySnapshot(
                config.shardId + ":demo-entity",
                config.shardId,
                config.dimension,
                type,
                x,
                config.surfaceY + 1.0D,
                5.5D,
                0.0F,
                0.0F,
                label
        ));
    }

    private static MeshEntitySnapshot normalizeEntity(NodeConfig config, MeshEntitySnapshot entity) {
        String entityId = entity.entityId() == null || entity.entityId().isBlank()
                ? config.shardId + ":entity-" + Math.round(entity.x()) + "-" + Math.round(entity.z())
                : entity.entityId();
        String shardId = entity.shardId() == null || entity.shardId().isBlank() ? config.shardId : entity.shardId();
        String type = entity.type() == null || entity.type().isBlank() ? "minecraft:pig" : entity.type();
        return new MeshEntitySnapshot(
                entityId, shardId, entity.dimension(), type, entity.x(), entity.y(), entity.z(), entity.yaw(), entity.pitch(), entity.customName(),
                entity.blockState(), entity.item(), entity.itemAmount(), entity.itemStackData(), entity.velocityX(), entity.velocityY(), entity.velocityZ());
    }

    private static MeshEntitySnapshot retargetSnapshot(String entityId, String shardId, MeshEntitySnapshot snapshot) {
        return new MeshEntitySnapshot(
                entityId,
                shardId,
                snapshot.dimension(),
                snapshot.type(),
                snapshot.x(),
                snapshot.y(),
                snapshot.z(),
                snapshot.yaw(),
                snapshot.pitch(),
                ownerAwareName(snapshot.customName(), shardId),
                snapshot.blockState(),
                snapshot.item(),
                snapshot.itemAmount(),
                snapshot.itemStackData(),
                snapshot.velocityX(),
                snapshot.velocityY(),
                snapshot.velocityZ());
    }

    private static String ownerAwareName(String customName, String shardId) {
        if (customName == null || customName.isBlank()) {
            return customName;
        }

        // The demo names include their initial owner, e.g. "west shard cow".
        // When the same mesh entity transfers, rename the display label so tests
        // can see which shard is now authoritative without changing the stable id.
        return customName
                .replaceFirst("(?i)^(west|east) shard ", shardId + " shard ")
                .replaceFirst("(?i)^shard [^ ]+ ", "shard " + shardId + " ");
    }

    private ChunkSnapshot makeChunkSnapshot(int chunkX, int chunkZ) {
        List<BlockLayer> layers = new ArrayList<>();
        layers.add(new BlockLayer(config.baseFromY, config.subsurfaceFromY, config.baseBlock));
        layers.add(new BlockLayer(config.subsurfaceFromY, config.surfaceY, config.subsurfaceBlock));
        layers.add(new BlockLayer(config.surfaceY, config.surfaceY + 1, config.surfaceBlock));

        List<ChunkBlock> blocks = blockOverrides.entrySet().stream()
                .filter(entry -> Math.floorDiv(entry.getKey().x(), 16) == chunkX && Math.floorDiv(entry.getKey().z(), 16) == chunkZ)
                .map(entry -> new ChunkBlock(entry.getKey().x(), entry.getKey().y(), entry.getKey().z(), entry.getValue()))
                .toList();

        return new ChunkSnapshot(config.shardId, config.dimension, chunkX, chunkZ, layers, blocks);
    }

    private static NodeConfig loadConfig() throws Exception {
        String configPath = System.getProperty("config", "node.json");
        Path path = Path.of(configPath);
        if (!Files.exists(path)) {
            NodeConfig defaults = new NodeConfig();
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), defaults);
            System.out.println("[node] wrote default config to " + path.toAbsolutePath());
            return defaults;
        }
        return MAPPER.readValue(path.toFile(), NodeConfig.class);
    }

    private static final class MutableMeshEntity {
        private final String entityId;
        private final String shardId;
        private final String dimension;
        private final String type;
        private final String baseName;
        private final double baseX;
        private final double baseY;
        private final double baseZ;
        private final float basePitch;
        private final double motionPhaseRadians;
        private volatile double x;
        private volatile double y;
        private volatile double z;
        private volatile float yaw;
        private volatile float pitch;
        private volatile String customName;
        private volatile double health = 12.0D;
        private volatile int interactions = 0;

        private MutableMeshEntity(String entityId,
                                  String shardId,
                                  String dimension,
                                  String type,
                                  String baseName,
                                  double x,
                                  double y,
                                  double z,
                                  float yaw,
                                  float pitch,
                                  String customName) {
            this.entityId = entityId;
            this.shardId = shardId;
            this.dimension = dimension;
            this.type = type;
            this.baseName = baseName;
            this.baseX = x;
            this.baseY = y;
            this.baseZ = z;
            this.basePitch = pitch;
            this.motionPhaseRadians = (Math.floorMod(entityId.hashCode(), 6283) / 1000.0D);
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.customName = customName;
        }

        private static MutableMeshEntity from(MeshEntitySnapshot snapshot) {
            String name = snapshot.customName() == null || snapshot.customName().isBlank() ? snapshot.entityId() : snapshot.customName();
            return new MutableMeshEntity(
                    snapshot.entityId(),
                    snapshot.shardId(),
                    snapshot.dimension(),
                    snapshot.type(),
                    name,
                    snapshot.x(),
                    snapshot.y(),
                    snapshot.z(),
                    snapshot.yaw(),
                    snapshot.pitch(),
                    name
            );
        }

        /**
         * Import an entity that was already moving on another shard.
         *
         * The demo motion is generated around a hidden centre point:
         *   x = baseX + cos(theta) * radius
         *   z = baseZ + sin(theta) * radius
         *
         * The first handoff build used the entity's current x/z as the new baseX/baseZ.
         * On the target shard the next motion tick then added the radius again, making
         * the entity appear offset/jump after crossing the seam.
         *
         * For transferred entities, derive the hidden centre from the incoming current
         * position and the target shard's current theta, so the next snapshot continues
         * from the same world-space position instead of adding a second offset.
         */
        private static MutableMeshEntity fromTransferred(MeshEntitySnapshot snapshot, NodeConfig config, long nowMillis) {
            String name = snapshot.customName() == null || snapshot.customName().isBlank() ? snapshot.entityId() : snapshot.customName();
            double baseX = snapshot.x();
            double baseZ = snapshot.z();

            if (config.demoEntityMotionEnabled && config.demoEntityMotionRadiusBlocks > 0.0D) {
                double periodMillis = Math.max(1000.0D, (double) config.demoEntityMotionPeriodMillis);
                double phase = Math.floorMod(snapshot.entityId().hashCode(), 6283) / 1000.0D;
                double theta = ((nowMillis % (long) periodMillis) / periodMillis) * Math.PI * 2.0D + phase;
                double radius = config.demoEntityMotionRadiusBlocks;
                baseX = snapshot.x() - Math.cos(theta) * radius;
                baseZ = snapshot.z() - Math.sin(theta) * radius;
            }

            MutableMeshEntity entity = new MutableMeshEntity(
                    snapshot.entityId(),
                    snapshot.shardId(),
                    snapshot.dimension(),
                    snapshot.type(),
                    name,
                    baseX,
                    snapshot.y(),
                    baseZ,
                    snapshot.yaw(),
                    snapshot.pitch(),
                    name
            );

            // Keep the entity at the exact world-space position handed over by the
            // source shard. The constructor stores its x/z arguments as both the
            // hidden motion centre and the current visible position. For transfers
            // those are different values: baseX/baseZ is the derived orbit centre,
            // while snapshot.x/snapshot.z is the visible position at the seam.
            // Without this assignment the gateway receives one snapshot at the
            // hidden centre, so the mob appears to move toward the centre and then
            // snaps back on the next motion tick.
            entity.x = snapshot.x();
            entity.y = snapshot.y();
            entity.z = snapshot.z();
            entity.yaw = snapshot.yaw();
            entity.pitch = snapshot.pitch();
            return entity;
        }

        private void updateMotion(NodeConfig config, long nowMillis) {
            if (!config.demoEntityMotionEnabled || config.demoEntityMotionRadiusBlocks <= 0.0D) {
                return;
            }

            double periodMillis = Math.max(1000.0D, (double) config.demoEntityMotionPeriodMillis);
            double theta = ((nowMillis % (long) periodMillis) / periodMillis) * Math.PI * 2.0D + motionPhaseRadians;
            double radius = config.demoEntityMotionRadiusBlocks;

            double oldX = this.x;
            double oldZ = this.z;
            double nextX = baseX + Math.cos(theta) * radius;
            double nextZ = baseZ + Math.sin(theta) * radius;
            if (!config.demoEntityMotionCanCrossShardBounds) {
                nextX = clamp(nextX, config.bounds.minX() + 0.5D, config.bounds.maxX() - 0.5D);
                nextZ = clamp(nextZ, config.bounds.minZ() + 0.5D, config.bounds.maxZ() - 0.5D);
            }

            this.x = nextX;
            this.y = baseY;
            this.z = nextZ;
            this.pitch = basePitch;

            double dx = nextX - oldX;
            double dz = nextZ - oldZ;
            if ((dx * dx + dz * dz) > 0.0001D) {
                // Minestom/Minecraft yaw convention: 0 faces +Z, 90 faces -X, -90 faces +X.
                this.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            }
        }

        private static double clamp(double value, double min, double max) {
            return Math.max(min, Math.min(max, value));
        }

        private MeshEntitySnapshot snapshot() {
            return new MeshEntitySnapshot(entityId, shardId, dimension, type, x, y, z, yaw, pitch, customName);
        }
    }
    private PortalResolveResponse handlePortalResolve(PortalResolveRequest request) {
        String nodeDimension = com.servermesh.common.world.MeshDimension.normalize(config.dimension);
        if (request == null) {
            return PortalResolveResponse.fail(nodeDimension, "missing portal resolve request");
        }
        String requestedDimension = com.servermesh.common.world.MeshDimension.normalize(request.targetDimension());
        if (!nodeDimension.equals(requestedDimension)) {
            return PortalResolveResponse.fail(nodeDimension, "node serves " + nodeDimension + " not " + requestedDimension);
        }
        return PortalResolveResponse.ok(
                nodeDimension,
                request.requestedX(),
                request.requestedY(),
                request.requestedZ(),
                request.yaw(),
                request.pitch(),
                false,
                false,
                "standalone node accepted requested portal destination"
        );
    }

}
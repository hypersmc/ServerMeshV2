package com.servermesh.gateway.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.entity.EntityDelta;
import com.servermesh.common.entity.EntityInteractionRequest;
import com.servermesh.common.entity.EntityInteractionResponse;
import com.servermesh.common.entity.EntityStreamRequest;
import com.servermesh.common.entity.EntityStreamResponse;
import com.servermesh.common.entity.EntityTransferRequest;
import com.servermesh.common.entity.EntityTransferResponse;
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;
import com.servermesh.nodeapi.MeshNodeEndpoints;

import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.entity.metadata.item.ItemEntityMeta;
import net.minestom.server.entity.metadata.other.FallingBlockMeta;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.play.ClientInteractEntityPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerDiggingPacket;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Polls shard-owned semantic entities and materializes them as real gateway-side
 * Minestom entities in the single client-facing world stream.
 *
 * The gateway owns the Minecraft entity ids the client sees. Shards own the
 * semantic mesh entity ids and simulation state. Client entity interaction
 * packets are resolved back through this mapping and routed to the owning shard.
 */
public final class EntityStreamManager implements AutoCloseable {
    private static final String FALLBACK_ENTITY_TYPE = "minecraft:pig";
    private static final double ENTITY_INTERACTION_REACH_BLOCKS = 7.0D;
    /**
     * Vanilla clients can send more than one packet for one right-click, for example
     * INTERACT_AT plus INTERACT, and sometimes main-hand plus off-hand. The mesh
     * protocol should see one semantic interaction, not every raw client packet.
     */
    private static final long ENTITY_INTERACTION_DEDUP_MILLIS = 250L;
    private static final double ITEM_PICKUP_RADIUS_BLOCKS = 1.35D;
    private static final long GATEWAY_DROP_PICKUP_GRACE_MILLIS = 1100L;
    private static final double PLAYER_EYE_HEIGHT_BLOCKS = 1.62D;
    private static final double VANILLA_DROP_FORWARD_OFFSET = 0.30D;
    private static final double VANILLA_DROP_FORWARD_VELOCITY = 0.32D;
    private static final double VANILLA_DROP_UPWARD_VELOCITY = 0.10D;
    private static final double VANILLA_DROP_RANDOM_SPREAD = 0.02D;

    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final InstanceContainer instance;
    private final GatewayDimensionInstances instances;
    private final PlayerDimensionManager playerDimensions;
    private final Predicate<UUID> paperInventoryAuthority;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-entity-stream");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService interactionExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-entity-interact");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService handoffExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-entity-handoff");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong interactionSequence = new AtomicLong();
    private final AtomicLong handoffSequence = new AtomicLong();
    private final Map<String, TrackedEntity> tracked = new ConcurrentHashMap<>();
    private final Map<String, RecentInteraction> recentInteractions = new ConcurrentHashMap<>();
    private final Set<String> pendingEntityHandoffs = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingItemPickups = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> pickupBlockedUntilMillis = new ConcurrentHashMap<>();
    private final Map<String, Long> lastEntityHandoffMillis = new ConcurrentHashMap<>();

    public EntityStreamManager(GatewayConfig config,
                        RegionDirectory directory,
                        MeshNodeClient shardClient,
                        ShardHealthMonitor healthMonitor,
                        InstanceContainer instance,
                        PlayerDimensionManager playerDimensions) {
        this(config, directory, shardClient, healthMonitor,
                GatewayDimensionInstances.single(instance, config), playerDimensions, ignored -> false);
    }

    public EntityStreamManager(GatewayConfig config,
                        RegionDirectory directory,
                        MeshNodeClient shardClient,
                        ShardHealthMonitor healthMonitor,
                        GatewayDimensionInstances instances,
                        PlayerDimensionManager playerDimensions) {
        this(config, directory, shardClient, healthMonitor, instances, playerDimensions, ignored -> false);
    }

    public EntityStreamManager(GatewayConfig config,
                        RegionDirectory directory,
                        MeshNodeClient shardClient,
                        ShardHealthMonitor healthMonitor,
                        GatewayDimensionInstances instances,
                        PlayerDimensionManager playerDimensions,
                        Predicate<UUID> paperInventoryAuthority) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.instance = this.instances.defaultInstance();
        this.playerDimensions = playerDimensions == null ? new PlayerDimensionManager(config) : playerDimensions;
        this.paperInventoryAuthority = Objects.requireNonNull(paperInventoryAuthority, "paperInventoryAuthority");
    }

    public void start() {
        long interval = Math.max(100L, config.entityStreamIntervalMillis);
        scheduler.scheduleWithFixedDelay(this::safePoll, 500L, interval, TimeUnit.MILLISECONDS);
    }


    public boolean denyPacketBecausePlayerFrozen(PlayerPacketEvent event, String reason) {
        ClientPacket packet = event.getPacket();
        if (!(packet instanceof ClientInteractEntityPacket interactPacket)) {
            return false;
        }
        TrackedLookup lookup = lookupByClientEntityId(interactPacket.targetId(), playerDimensions.dimension(event.getPlayer()));
        if (lookup == null) {
            return false;
        }
        event.setCancelled(true);
        sendActionBar(event.getPlayer(), Component.text(reason));
        return true;
    }

    public void onShardUnavailable(String shardId) {
        pendingEntityHandoffs.clear();
        recentInteractions.clear();
        instance.scheduleNextTick(inst -> {
            for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
                TrackedEntity trackedEntity = entry.getValue();
                if (shardId.equals(trackedEntity.shardId)) {
                    removeTracked(entry.getKey(), trackedEntity, "shard " + shardId + " unavailable guardrail");
                }
            }
        });
    }

    public void handlePacket(PlayerPacketEvent event) {
        ClientPacket packet = event.getPacket();
        if (packet instanceof ClientPlayerDiggingPacket digPacket && isDropItemStatus(digPacket.status())) {
            event.setCancelled(true);
            routeItemDrop(event.getPlayer(), digPacket.status());
            return;
        }
        if (!(packet instanceof ClientInteractEntityPacket interactPacket)) {
            return;
        }

        TrackedLookup lookup = lookupByClientEntityId(interactPacket.targetId(), playerDimensions.dimension(event.getPlayer()));
        if (lookup == null) {
            // Not a mesh entity controlled by this stream manager. Leave it to Minestom.
            return;
        }

        event.setCancelled(true);
        routeEntityInteraction(event.getPlayer(), interactPacket, lookup.meshEntityId(), lookup.trackedEntity());
    }

    public void handlePush(String reportingShardId, String operation, JsonNode payload, ObjectMapper mapper) {
        if (!config.paperEntityDeltaBridgeEnabled) {
            return;
        }
        if (!MeshNodeEndpoints.ENTITY_DELTA.equals(operation)) {
            return;
        }
        try {
            EntityDelta delta = mapper.treeToValue(payload, EntityDelta.class);
            applyEntityDelta(reportingShardId, delta);
        } catch (Exception e) {
            System.err.printf("[gateway] entity delta decode failed from %s: %s%n", reportingShardId, e.getMessage());
        }
    }

    private void applyEntityDelta(String reportingShardId, EntityDelta delta) {
        if (delta == null || delta.entityId() == null || delta.entityId().isBlank()) {
            return;
        }
        String payloadShardId = delta.shardId() == null || delta.shardId().isBlank() ? reportingShardId : delta.shardId();
        if (payloadShardId == null || payloadShardId.isBlank()) {
            return;
        }

        String shardId = canonicalShardIdForDelta(reportingShardId, payloadShardId, delta);
        if (shardId == null || shardId.isBlank()) {
            if (config.paperEntityDeltaBridgeDebug) {
                System.err.printf("[gateway] ignored entity delta from unknown shard alias: connection=%s payload=%s entity=%s%n",
                        reportingShardId, payloadShardId, delta.entityId());
            }
            return;
        }
        if (healthMonitor.isUnavailable(shardId)) {
            return;
        }

        if (EntityDelta.REMOVE.equals(delta.action())) {
            String key = trackKey(delta.dimension(), delta.entityId());
            instanceFor(delta.dimension()).scheduleNextTick(inst -> {
                TrackedEntity existing = tracked.get(key);
                if (existing != null && shardId.equals(existing.shardId)) {
                    removeTracked(key, existing, delta.reason() == null ? "entity delta remove" : delta.reason());
                }
            });
            return;
        }

        if (!hasAnyPlayers()) {
            // Paper can still push native mob/falling-block deltas while no gateway player is
            // watching. Do not materialize them just to despawn them on the next poll.
            return;
        }

        MeshEntitySnapshot rawSnapshot = delta.snapshot();
        if (rawSnapshot == null) {
            return;
        }
        final MeshEntitySnapshot snapshot = snapshotWithShard(rawSnapshot, shardId);
        if (!delta.entityId().equals(snapshot.entityId())) {
            System.err.printf("[gateway] ignored entity delta with mismatched entity id: delta=%s snapshot=%s%n",
                    delta.entityId(), snapshot.entityId());
            return;
        }

        if (!hasInterestedPlayer(snapshot)) {
            String key = trackKey(snapshot);
            instanceFor(snapshot.dimension()).scheduleNextTick(inst -> {
                TrackedEntity existing = tracked.get(key);
                if (existing != null) {
                    removeTracked(key, existing, "left entity delta interest window");
                }
            });
            return;
        }

        maybeStartEntityHandoff(snapshot);
        long now = System.currentTimeMillis();
        instanceFor(snapshot.dimension()).scheduleNextTick(inst -> {
            if (!isEntityChunkLoaded(snapshot)) {
                loadEntityChunk(snapshot);
                return;
            }
            String key = trackKey(snapshot);
            TrackedEntity existing = tracked.get(key);
            if (existing == null) {
                spawn(snapshot, now);
            } else {
                applySnapshot(key, existing, snapshot, now);
            }
            if (config.paperEntityDeltaBridgeDebug) {
                System.out.printf("[gateway] entity delta %s %s from %s at %.2f %.2f %.2f reason=%s%n",
                        delta.action(), snapshot.entityId(), shardId, snapshot.x(), snapshot.y(), snapshot.z(), delta.reason());
            }
        });
    }

    private MeshEntitySnapshot normalizeSnapshotForRoute(ShardRoute route, MeshEntitySnapshot snapshot) {
        if (route == null || snapshot == null || snapshot.entityId() == null || snapshot.entityId().isBlank()) {
            return null;
        }
        if (!route.dimension().equals(snapshot.dimension())) {
            return null;
        }
        if (route.shardId().equals(snapshot.shardId())) {
            return snapshot;
        }
        // Real Paper adapters may still advertise their plugin shard id while the gateway route keeps an
        // older/shorter alias. If this route owns the entity position, canonicalize the snapshot to the
        // route id so polling and persistent deltas do not fight each other and blink the entity in/out.
        if (!route.bounds().containsBlockExpanded(snapshot.x(), snapshot.z(), config.entityHandoffHysteresisBlocks + 1.0D)) {
            return null;
        }
        return snapshotWithShard(snapshot, route.shardId());
    }

    private String canonicalShardIdForDelta(String reportingShardId, String payloadShardId, EntityDelta delta) {
        if (payloadShardId != null && directory.byId(payloadShardId).isPresent()) {
            return payloadShardId;
        }
        if (reportingShardId != null && directory.byId(reportingShardId).isPresent()) {
            return reportingShardId;
        }

        MeshEntitySnapshot snapshot = delta.snapshot();
        if (snapshot != null) {
            Optional<ShardRoute> owner = directory.ownerForBlockIfInBounds(snapshot.dimension(), snapshot.x(), snapshot.z());
            if (owner.isPresent()) {
                return owner.get().shardId();
            }
        }

        TrackedEntity existing = tracked.get(trackKey(delta.dimension(), delta.entityId()));
        if (existing != null) {
            return existing.shardId;
        }
        return null;
    }

    private MeshEntitySnapshot snapshotWithShard(MeshEntitySnapshot snapshot, String shardId) {
        if (snapshot == null || shardId == null || shardId.isBlank() || shardId.equals(snapshot.shardId())) {
            return snapshot;
        }
        return new MeshEntitySnapshot(
                snapshot.entityId(),
                shardId,
                snapshot.dimension(),
                snapshot.type(),
                snapshot.x(),
                snapshot.y(),
                snapshot.z(),
                snapshot.yaw(),
                snapshot.pitch(),
                snapshot.customName(),
                snapshot.blockState(),
                snapshot.item(),
                snapshot.itemAmount(),
                snapshot.itemStackData(),
                snapshot.velocityX(),
                snapshot.velocityY(),
                snapshot.velocityZ()
        );
    }

    private void routeEntityInteraction(Player player,
                                        ClientInteractEntityPacket packet,
                                        String meshEntityId,
                                        TrackedEntity trackedEntity) {
        if (healthMonitor.isUnavailable(trackedEntity.shardId)) {
            sendActionBar(player, Component.text("Mesh entity action denied: shard " + trackedEntity.shardId + " is " + healthMonitor.stateName(trackedEntity.shardId)));
            return;
        }

        if (!isWithinEntityReach(player, trackedEntity.entity)) {
            sendActionBar(player, Component.text("Mesh entity action denied: too far away"));
            return;
        }

        EntityAction action = parseAction(packet.type());
        if (action == null) {
            sendActionBar(player, Component.text("Mesh entity action ignored: unknown interact type"));
            return;
        }

        if (isOffHandInteraction(action)) {
            // Main hand is the canonical semantic action for this MVP. Without this,
            // one physical right-click can route twice when the client also tries off-hand.
            return;
        }

        if (isDuplicateInteraction(player, meshEntityId, action)) {
            return;
        }

        Optional<ShardRoute> route = directory.byId(trackedEntity.shardId);
        if (route.isEmpty()) {
            sendActionBar(player, Component.text("Mesh entity action failed: missing shard route " + trackedEntity.shardId));
            return;
        }

        long sequence = interactionSequence.incrementAndGet();
        String interactionDimension = trackedEntity.lastSnapshot == null
                ? playerDimensions.dimension(player)
                : trackedEntity.lastSnapshot.dimension();
        EntityInteractionRequest request = new EntityInteractionRequest(
                player.getUuid(),
                sequence,
                action.action(),
                interactionDimension,
                meshEntityId,
                player.getPosition().x(),
                player.getPosition().y(),
                player.getPosition().z(),
                packet.sneaking(),
                action.hand(),
                action.targetX(),
                action.targetY(),
                action.targetZ()
        );

        if (EntityInteractionRequest.ATTACK.equals(action.action())) {
            // Immediate visual feedback while the authoritative shard response is in flight.
            instanceFor(trackedEntity.lastSnapshot == null ? null : trackedEntity.lastSnapshot.dimension()).scheduleNextTick(inst -> trackedEntity.entity.triggerStatus((byte) 2));
        }

        interactionExecutor.submit(() -> {
            try {
                EntityInteractionResponse response = shardClient.interactEntity(route.get(), request);
                if (!response.ok()) {
                    sendActionBar(player, Component.text("Mesh entity action rejected by " + route.get().shardId() + ": " + response.message()));
                    return;
                }

                instanceFor(trackedEntity.lastSnapshot == null ? null : trackedEntity.lastSnapshot.dimension()).scheduleNextTick(inst -> {
                    String key = trackKey(trackedEntity.lastSnapshot == null ? null : trackedEntity.lastSnapshot.dimension(), meshEntityId);
                    TrackedEntity latest = tracked.get(key);
                    if (latest == null) {
                        return;
                    }
                    if (response.removed()) {
                        removeTracked(key, latest, "removed by shard interaction");
                        return;
                    }
                    if (response.snapshot() != null) {
                        applySnapshot(key, latest, response.snapshot(), System.currentTimeMillis());
                    }
                });

                sendActionBar(player, Component.text("Mesh entity " + action.action().toLowerCase() + " routed to " + route.get().shardId()));
            } catch (Exception e) {
                System.err.printf("[gateway] entity %s route to %s failed for %s: %s%n",
                        action.action(), route.get().shardId(), meshEntityId, e.getMessage());
                sendActionBar(player, Component.text("Mesh entity action failed: " + route.get().shardId()));
            }
        });
    }

    private EntityAction parseAction(ClientInteractEntityPacket.Type type) {
        if (type instanceof ClientInteractEntityPacket.Attack) {
            return new EntityAction(EntityInteractionRequest.ATTACK, "", 0.0D, 0.0D, 0.0D);
        }
        if (type instanceof ClientInteractEntityPacket.Interact interact) {
            return new EntityAction(EntityInteractionRequest.INTERACT, handName(interact.hand()), 0.0D, 0.0D, 0.0D);
        }
        if (type instanceof ClientInteractEntityPacket.InteractAt interactAt) {
            // Keep the exact action for the shard, but dedupe it with INTERACT below.
            return new EntityAction(EntityInteractionRequest.INTERACT_AT, handName(interactAt.hand()), interactAt.targetX(), interactAt.targetY(), interactAt.targetZ());
        }
        return null;
    }

    private boolean isDuplicateInteraction(Player player, String meshEntityId, EntityAction action) {
        String canonicalAction = canonicalAction(action.action());
        String key = player.getUuid() + ":" + meshEntityId + ":" + canonicalAction;
        long now = System.currentTimeMillis();
        RecentInteraction previous = recentInteractions.put(key, new RecentInteraction(now));
        pruneRecentInteractions(now);
        return previous != null && now - previous.timeMillis() <= ENTITY_INTERACTION_DEDUP_MILLIS;
    }

    private void pruneRecentInteractions(long now) {
        long maxAge = ENTITY_INTERACTION_DEDUP_MILLIS * 4L;
        recentInteractions.entrySet().removeIf(entry -> now - entry.getValue().timeMillis() > maxAge);
    }

    private static String canonicalAction(String action) {
        if (EntityInteractionRequest.INTERACT.equals(action) || EntityInteractionRequest.INTERACT_AT.equals(action)) {
            return EntityInteractionRequest.INTERACT;
        }
        return action == null ? "" : action;
    }

    private static boolean isOffHandInteraction(EntityAction action) {
        if (EntityInteractionRequest.ATTACK.equals(action.action())) {
            return false;
        }
        String hand = action.hand();
        return hand != null && hand.toUpperCase().contains("OFF");
    }

    private static String handName(PlayerHand hand) {
        return hand == null ? "" : hand.name();
    }

    private TrackedLookup lookupByClientEntityId(int clientEntityId, String viewerDimension) {
        String dimension = com.servermesh.common.world.MeshDimension.normalize(viewerDimension);
        for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
            TrackedEntity trackedEntity = entry.getValue();
            if (trackedEntity.entity.getEntityId() != clientEntityId) {
                continue;
            }
            MeshEntitySnapshot snapshot = trackedEntity.lastSnapshot;
            if (snapshot != null && !dimension.equals(com.servermesh.common.world.MeshDimension.normalize(snapshot.dimension()))) {
                continue;
            }
            String meshEntityId = snapshot == null ? entry.getKey() : snapshot.entityId();
            return new TrackedLookup(meshEntityId, trackedEntity);
        }
        return null;
    }

    private boolean isWithinEntityReach(Player player, Entity entity) {
        double reach = ENTITY_INTERACTION_REACH_BLOCKS;
        return player.getPosition().distanceSquared(entity.getPosition()) <= reach * reach;
    }

    private void safePoll() {
        try {
            poll();
        } catch (Throwable t) {
            System.err.println("[gateway] entity stream loop failed: " + t.getMessage());
            t.printStackTrace();
        }
    }

    private void poll() {
        long now = System.currentTimeMillis();
        removeEntitiesFromUnavailableShards(now);

        if (!hasAnyPlayers()) {
            despawnMissingEntities(now, true);
            return;
        }

        Map<String, MeshEntitySnapshot> visible = new LinkedHashMap<>();
        for (String configuredDimension : instances.dimensions()) {
            String dimension = com.servermesh.common.world.MeshDimension.normalize(configuredDimension);
            InstanceContainer dimensionInstance = instanceFor(dimension);
            for (Player player : dimensionInstance.getPlayers()) {
                if (!player.isOnline()) {
                    continue;
                }
                if (!dimension.equals(playerDimensions.dimension(player))) {
                    continue;
                }
                for (ShardRoute shard : directory.shards(dimension)) {
                    if (!healthMonitor.isOnline(shard.shardId())) {
                        continue;
                    }

                    EntityStreamRequest request = new EntityStreamRequest(
                            dimension,
                            player.getPosition().x(),
                            player.getPosition().y(),
                            player.getPosition().z(),
                            config.entityStreamRadiusBlocks
                    );
                    try {
                        EntityStreamResponse response = shardClient.entitiesNear(shard, request);
                        if (response.entities() == null) continue;
                        for (MeshEntitySnapshot entity : response.entities()) {
                            MeshEntitySnapshot normalized = normalizeSnapshotForRoute(shard, entity);
                            if (normalized == null || !dimension.equals(normalized.dimension())) continue;
                            maybeStartEntityHandoff(normalized);
                            visible.put(normalized.dimension() + ":" + normalized.entityId(), normalized);
                        }
                    } catch (Exception e) {
                        // Health monitor is responsible for declaring the shard offline. The entity stream
                        // should not spam players for a transient failed poll.
                        System.err.printf("[gateway] entity poll failed for shard %s: %s%n", shard.shardId(), e.getMessage());
                    }
                }
            }
        }

        instance.scheduleNextTick(inst -> applyVisibleEntities(visible, now));
    }

    private void maybeStartEntityHandoff(MeshEntitySnapshot snapshot) {
        if (!config.entityHandoffEnabled) {
            return;
        }
        if (snapshot == null || snapshot.entityId() == null || snapshot.entityId().isBlank()) {
            return;
        }
        if (pendingEntityHandoffs.contains(snapshot.entityId())) {
            return;
        }

        Optional<ShardRoute> sourceOpt = directory.byId(snapshot.shardId());
        if (sourceOpt.isEmpty()) {
            return;
        }
        ShardRoute source = sourceOpt.get();
        ShardRoute target = directory.ownerForBlock(snapshot.dimension(), snapshot.x(), snapshot.z());
        if (source.shardId().equals(target.shardId())) {
            return;
        }
        if (!healthMonitor.isOnline(source.shardId()) || !healthMonitor.isOnline(target.shardId())) {
            return;
        }
        if (!isPastEntityHandoffHysteresis(source, target, snapshot.x(), snapshot.z())) {
            return;
        }

        long now = System.currentTimeMillis();
        long cooldown = Math.max(0L, config.entityHandoffCooldownMillis);
        Long last = lastEntityHandoffMillis.get(snapshot.entityId());
        if (last != null && now - last < cooldown) {
            return;
        }

        if (!pendingEntityHandoffs.add(snapshot.entityId())) {
            return;
        }

        MeshEntitySnapshot frozen = snapshot;
        handoffExecutor.submit(() -> runEntityHandoff(source, target, frozen));
    }

    private boolean isPastEntityHandoffHysteresis(ShardRoute source, ShardRoute target, double x, double z) {
        double h = Math.max(0.0D, config.entityHandoffHysteresisBlocks);

        if (target.bounds().minX() > source.bounds().maxX() && x < target.bounds().minX() + h) {
            return false;
        }
        if (target.bounds().maxX() < source.bounds().minX() && x > target.bounds().maxX() - h) {
            return false;
        }
        if (target.bounds().minZ() > source.bounds().maxZ() && z < target.bounds().minZ() + h) {
            return false;
        }
        if (target.bounds().maxZ() < source.bounds().minZ() && z > target.bounds().maxZ() - h) {
            return false;
        }

        return target.bounds().containsBlock(x, z);
    }

    private void runEntityHandoff(ShardRoute source, ShardRoute target, MeshEntitySnapshot snapshot) {
        String transferId = "entity-handoff-" + handoffSequence.incrementAndGet();
        try {
            MeshEntitySnapshot targetSnapshot = new MeshEntitySnapshot(
                    snapshot.entityId(),
                    target.shardId(),
                    snapshot.dimension(),
                    snapshot.type(),
                    snapshot.x(),
                    snapshot.y(),
                    snapshot.z(),
                    snapshot.yaw(),
                    snapshot.pitch(),
                    snapshot.customName(),
                    snapshot.blockState(),
                    snapshot.item(),
                    snapshot.itemAmount(),
                    snapshot.itemStackData(),
                    snapshot.velocityX(),
                    snapshot.velocityY(),
                    snapshot.velocityZ()
            );
            EntityTransferRequest importRequest = new EntityTransferRequest(
                    transferId,
                    snapshot.entityId(),
                    snapshot.dimension(),
                    source.shardId(),
                    target.shardId(),
                    targetSnapshot,
                    "entity crossed into " + target.shardId()
            );
            EntityTransferResponse imported = shardClient.importEntity(target, importRequest);
            if (!imported.ok()) {
                System.err.printf("[gateway] entity handoff %s import failed %s -> %s for %s: %s%n",
                        transferId, source.shardId(), target.shardId(), snapshot.entityId(), imported.message());
                return;
            }

            EntityTransferRequest exportRequest = new EntityTransferRequest(
                    transferId,
                    snapshot.entityId(),
                    source.shardId(),
                    target.shardId(),
                    snapshot,
                    "entity imported by " + target.shardId()
            );
            EntityTransferResponse exported = shardClient.exportEntity(source, exportRequest);
            if (!exported.ok()) {
                System.err.printf("[gateway] entity handoff %s export warning %s -> %s for %s: %s%n",
                        transferId, source.shardId(), target.shardId(), snapshot.entityId(), exported.message());
            }

            long now = System.currentTimeMillis();
            lastEntityHandoffMillis.put(snapshot.entityId(), now);
            MeshEntitySnapshot applied = imported.snapshot() == null ? targetSnapshot : imported.snapshot();
            instanceFor(snapshot.dimension()).scheduleNextTick(inst -> {
                String key = trackKey(snapshot);
                TrackedEntity existing = tracked.get(key);
                if (existing != null) {
                    applySnapshot(key, existing, applied, System.currentTimeMillis());
                }
            });
            System.out.printf("[gateway] entity handoff %s complete: %s %s -> %s at %.2f %.2f %.2f%n",
                    transferId, snapshot.entityId(), source.shardId(), target.shardId(), snapshot.x(), snapshot.y(), snapshot.z());
        } catch (Exception e) {
            System.err.printf("[gateway] entity handoff failed %s -> %s for %s: %s%n",
                    source.shardId(), target.shardId(), snapshot.entityId(), e.getMessage());
        } finally {
            pendingEntityHandoffs.remove(snapshot.entityId());
        }
    }

    private void applyVisibleEntities(Map<String, MeshEntitySnapshot> visible, long now) {
        for (MeshEntitySnapshot snapshot : visible.values()) {
            if (!healthMonitor.isOnline(snapshot.shardId())) {
                continue;
            }

            String key = trackKey(snapshot);
            TrackedEntity existing = tracked.get(key);
            if (existing == null) {
                spawn(snapshot, now);
                continue;
            }

            applySnapshot(key, existing, snapshot, now);
        }

        despawnMissingEntities(now, false);
        tryPickupNearbyItems(now);
    }

    private void applySnapshot(String meshEntityId, TrackedEntity existing, MeshEntitySnapshot snapshot, long now) {
        if (!existing.typeKey.equals(normalizeType(snapshot.type()))) {
            removeTracked(meshEntityId, existing, "entity type changed");
            spawn(snapshot, now);
            return;
        }

        if (existing.lastSnapshot != null
                && !com.servermesh.common.world.MeshDimension.normalize(existing.lastSnapshot.dimension()).equals(com.servermesh.common.world.MeshDimension.normalize(snapshot.dimension()))) {
            removeTracked(meshEntityId, existing, "entity dimension changed");
            spawn(snapshot, now);
            return;
        }

        if (!existing.shardId.equals(snapshot.shardId())) {
            System.out.printf("[gateway] mesh entity %s authority owner changed %s -> %s%n",
                    meshEntityId, existing.shardId, snapshot.shardId());
            existing.shardId = snapshot.shardId();
        }

        existing.lastSeenMillis = now;
        existing.lastSnapshot = snapshot;
        applyEntityVelocity(existing.entity, snapshot);
        applyEntitySpecificData(existing.entity, snapshot);
        applyName(existing.entity, snapshot);

        if (!isEntityChunkLoaded(snapshot)) {
            loadEntityChunk(snapshot);
            return;
        }

        try {
            if (!existing.attached || existing.entity.getInstance() == null) {
                attachEntity(existing, snapshot);
            } else {
                existing.entity.teleport(pos(snapshot)).exceptionally(error -> {
                    existing.attached = false;
                    instanceFor(snapshot.dimension()).scheduleNextTick(inst -> attachEntity(existing, snapshot));
                    return null;
                });
            }
        } catch (RuntimeException error) {
            // Minestom can throw if an entity receives a movement delta before its currentChunk is
            // attached. Re-attach on the next tick instead of letting the scheduler crash.
            existing.attached = false;
            instanceFor(snapshot.dimension()).scheduleNextTick(inst -> attachEntity(existing, snapshot));
        }
    }

    private void spawn(MeshEntitySnapshot snapshot, long now) {
        String typeKey = normalizeType(snapshot.type());
        EntityType type = EntityType.fromKey(typeKey);
        if (type == null) {
            type = EntityType.fromKey(FALLBACK_ENTITY_TYPE);
            typeKey = FALLBACK_ENTITY_TYPE;
        }
        if (type == null) {
            System.err.printf("[gateway] cannot spawn mesh entity %s because no fallback entity type exists%n", snapshot.entityId());
            return;
        }

        Entity entity = new Entity(type);
        entity.setNoGravity(!isPhysicsDrivenEntity(snapshot));
        applyEntityVelocity(entity, snapshot);
        applyEntitySpecificData(entity, snapshot);
        applyName(entity, snapshot);
        TrackedEntity trackedEntity = new TrackedEntity(snapshot.shardId(), typeKey, entity, now, snapshot);
        tracked.put(trackKey(snapshot), trackedEntity);
        attachEntity(trackedEntity, snapshot);

        if (config.meshEntityLifecycleDebug) {
            System.out.printf("[gateway] spawned mesh entity %s from shard %s as %s at %.2f %.2f %.2f%n",
                    snapshot.entityId(), snapshot.shardId(), typeKey, snapshot.x(), snapshot.y(), snapshot.z());
        }
    }


    private boolean hasInterestedPlayer(MeshEntitySnapshot snapshot) {
        double radius = Math.max(1.0D, config.entityStreamRadiusBlocks);
        double radiusSq = radius * radius;
        String dimension = com.servermesh.common.world.MeshDimension.normalize(snapshot.dimension());
        for (Player player : instanceFor(dimension).getPlayers()) {
            if (!dimension.equals(playerDimensions.dimension(player))) {
                continue;
            }
            double dx = player.getPosition().x() - snapshot.x();
            double dy = player.getPosition().y() - snapshot.y();
            double dz = player.getPosition().z() - snapshot.z();
            if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                return true;
            }
        }
        return false;
    }

    private boolean isEntityChunkLoaded(MeshEntitySnapshot snapshot) {
        return instanceFor(snapshot.dimension()).getChunk(chunk(snapshot.x()), chunk(snapshot.z())) != null;
    }

    private void loadEntityChunk(MeshEntitySnapshot snapshot) {
        int chunkX = chunk(snapshot.x());
        int chunkZ = chunk(snapshot.z());
        instanceFor(snapshot.dimension()).loadChunk(chunkX, chunkZ).exceptionally(error -> {
            System.err.printf("[gateway] entity delta chunk load failed %d,%d for %s: %s%n",
                    chunkX, chunkZ, snapshot.entityId(), error.getMessage());
            return null;
        });
    }

    private void attachEntity(TrackedEntity trackedEntity, MeshEntitySnapshot snapshot) {
        if (!isEntityChunkLoaded(snapshot)) {
            loadEntityChunk(snapshot);
            return;
        }
        try {
            trackedEntity.entity.setInstance(instanceFor(snapshot.dimension()), pos(snapshot)).thenRun(() -> trackedEntity.attached = true)
                    .exceptionally(error -> {
                        trackedEntity.attached = false;
                        return null;
                    });
        } catch (RuntimeException error) {
            trackedEntity.attached = false;
            System.err.printf("[gateway] entity attach failed for %s: %s%n", snapshot.entityId(), error.getMessage());
        }
    }

    private static int chunk(double coordinate) {
        return Math.floorDiv((int) Math.floor(coordinate), Chunk.CHUNK_SIZE_X);
    }

    private void applyEntitySpecificData(Entity entity, MeshEntitySnapshot snapshot) {
        String type = normalizeType(snapshot.type());
        if ("minecraft:falling_block".equals(type)) {
            if (snapshot.blockState() == null || snapshot.blockState().isBlank()) {
                return;
            }
            Block block = Block.fromKey(snapshot.blockState());
            if (block == null) {
                System.err.printf("[gateway] falling block mesh entity %s has unknown block state %s; keeping default%n",
                        snapshot.entityId(), snapshot.blockState());
                return;
            }
            entity.editEntityMeta(FallingBlockMeta.class, meta -> meta.setBlock(block));
            return;
        }
        if (isItemEntityType(type)) {
            ItemStack stack = itemStack(snapshot);
            if (stack == null || stack.isAir()) {
                return;
            }
            entity.editEntityMeta(ItemEntityMeta.class, meta -> meta.setItem(stack));
        }
    }

    private void applyEntityVelocity(Entity entity, MeshEntitySnapshot snapshot) {
        if (entity == null || snapshot == null) {
            return;
        }
        if (!isPhysicsDrivenEntity(snapshot)) {
            return;
        }
        entity.setVelocity(new Vec(snapshot.velocityX(), snapshot.velocityY(), snapshot.velocityZ()));
    }

    private static boolean isPhysicsDrivenEntity(MeshEntitySnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        String type = normalizeType(snapshot.type());
        return isItemEntityType(type) || "minecraft:falling_block".equals(type);
    }

    private void applyName(Entity entity, MeshEntitySnapshot snapshot) {
        if (snapshot.customName() == null || snapshot.customName().isBlank()) {
            entity.setCustomNameVisible(false);
            return;
        }
        entity.setCustomName(Component.text(snapshot.customName()));
        entity.setCustomNameVisible(true);
    }

    private void removeEntitiesFromUnavailableShards(long now) {
        for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
            TrackedEntity trackedEntity = entry.getValue();
            if (healthMonitor.isOnline(trackedEntity.shardId)) {
                continue;
            }
            instanceFor(trackedEntity.lastSnapshot == null ? null : trackedEntity.lastSnapshot.dimension()).scheduleNextTick(inst -> removeTracked(entry.getKey(), trackedEntity, "shard " + trackedEntity.shardId + " unavailable"));
        }
    }

    private void despawnMissingEntities(long now, boolean force) {
        long grace = Math.max(0L, config.entityMissingDespawnMillis);
        for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
            TrackedEntity trackedEntity = entry.getValue();
            if (!force && now - trackedEntity.lastSeenMillis <= grace) {
                continue;
            }
            removeTracked(entry.getKey(), trackedEntity, force ? "no players in stream" : "left interest window");
        }
    }

    private void removeTracked(String meshEntityId, TrackedEntity trackedEntity, String reason) {
        if (!tracked.remove(meshEntityId, trackedEntity)) {
            return;
        }
        pendingItemPickups.remove(meshEntityId);
        pickupBlockedUntilMillis.remove(meshEntityId);
        trackedEntity.entity.remove();
        if (config.meshEntityLifecycleDebug) {
            System.out.printf("[gateway] despawned mesh entity %s from shard %s (%s)%n",
                    meshEntityId, trackedEntity.shardId, reason);
        }
    }

    private void tryPickupNearbyItems(long now) {
        for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
            MeshEntitySnapshot snapshot = entry.getValue().lastSnapshot;
            if (snapshot == null || !isItemEntityType(snapshot.type()) || snapshot.item() == null || snapshot.itemAmount() <= 0) {
                continue;
            }
            String key = trackKey(snapshot);
            if (pendingItemPickups.contains(key)) {
                continue;
            }
            Long blockedUntil = pickupBlockedUntilMillis.get(key);
            if (blockedUntil != null) {
                if (now < blockedUntil) {
                    continue;
                }
                pickupBlockedUntilMillis.remove(key, blockedUntil);
            }
            String dimension = com.servermesh.common.world.MeshDimension.normalize(snapshot.dimension());
            for (Player player : instanceFor(dimension).getPlayers()) {
                if (!dimension.equals(playerDimensions.dimension(player))) {
                    continue;
                }
                if (paperInventoryAuthority.test(player.getUuid())) {
                    // The real Paper player must perform native pickup so Paper
                    // removes the entity and mutates the one authoritative inventory.
                    // Never add this item to Minestom's shadow inventory as a fallback.
                    continue;
                }
                if (player.getPosition().distanceSquared(pos(snapshot)) <= ITEM_PICKUP_RADIUS_BLOCKS * ITEM_PICKUP_RADIUS_BLOCKS) {
                    routeItemPickup(player, snapshot, entry.getValue());
                    break;
                }
            }
        }
    }

    private void routeItemPickup(Player player, MeshEntitySnapshot snapshot, TrackedEntity trackedEntity) {
        if (!canFitWholeItemStack(player, snapshot)) {
            return;
        }
        String key = trackKey(snapshot);
        if (!pendingItemPickups.add(key)) {
            return;
        }
        Optional<ShardRoute> route = directory.byId(trackedEntity.shardId);
        if (route.isEmpty()) {
            pendingItemPickups.remove(key);
            return;
        }
        EntityInteractionRequest request = new EntityInteractionRequest(
                player.getUuid(),
                interactionSequence.incrementAndGet(),
                EntityInteractionRequest.PICKUP,
                snapshot.dimension(),
                snapshot.entityId(),
                player.getPosition().x(),
                player.getPosition().y(),
                player.getPosition().z(),
                false,
                "",
                snapshot.x(),
                snapshot.y(),
                snapshot.z()
        );
        interactionExecutor.submit(() -> {
            try {
                EntityInteractionResponse response = shardClient.interactEntity(route.get(), request);
                instanceFor(snapshot.dimension()).scheduleNextTick(inst -> {
                    pendingItemPickups.remove(key);
                    TrackedEntity latest = tracked.get(key);
                    if (response.ok() && response.removed()) {
                        giveItemLocally(player, snapshot);
                        if (latest != null) {
                            removeTracked(key, latest, "picked up by gateway player");
                        }
                    } else if (response.ok() && response.snapshot() != null && latest != null) {
                        applySnapshot(key, latest, response.snapshot(), System.currentTimeMillis());
                    }
                });
            } catch (Exception e) {
                pendingItemPickups.remove(key);
                System.err.printf("[gateway] item pickup route to %s failed for %s: %s%n",
                        route.get().shardId(), snapshot.entityId(), e.getMessage());
            }
        });
    }

    private void routeItemDrop(Player player, ClientPlayerDiggingPacket.Status status) {
        ItemStack held = player.getEquipment(EquipmentSlot.MAIN_HAND);
        if (held == null || held.isAir() || held.material() == null || held.amount() <= 0) {
            return;
        }
        int dropAmount = isDropStackStatus(status) ? held.amount() : 1;
        dropAmount = Math.max(1, Math.min(dropAmount, held.amount()));
        DropMotion motion = vanillaLikeDropMotion(player);
        String dimension = playerDimensions.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, motion.x(), motion.z());
        if (healthMonitor.isUnavailable(owner.shardId())) {
            sendActionBar(player, Component.text("Item drop denied: shard " + owner.shardId() + " is " + healthMonitor.stateName(owner.shardId())));
            return;
        }
        String entityId = "gateway-drop-" + UUID.randomUUID();
        MeshEntitySnapshot snapshot = new MeshEntitySnapshot(
                entityId,
                owner.shardId(),
                dimension,
                "minecraft:item",
                motion.x(),
                motion.y(),
                motion.z(),
                player.getPosition().yaw(),
                player.getPosition().pitch(),
                null,
                null,
                held.material().key().asString(),
                dropAmount,
                null,
                motion.velocityX(),
                motion.velocityY(),
                motion.velocityZ()
        );
        pickupBlockedUntilMillis.put(trackKey(snapshot), System.currentTimeMillis() + GATEWAY_DROP_PICKUP_GRACE_MILLIS);
        EntityTransferRequest request = new EntityTransferRequest(
                "gateway-item-drop-" + interactionSequence.incrementAndGet(),
                entityId,
                dimension,
                "gateway",
                owner.shardId(),
                snapshot,
                "gateway player dropped item"
        );
        int finalDropAmount = dropAmount;
        interactionExecutor.submit(() -> {
            try {
                EntityTransferResponse response = shardClient.importEntity(owner, request);
                if (!response.ok()) {
                    sendActionBar(player, Component.text("Item drop rejected by " + owner.shardId() + ": " + response.message()));
                    return;
                }
                instanceFor(dimension).scheduleNextTick(inst -> removeHeldItems(player, held.material(), finalDropAmount));
            } catch (Exception e) {
                System.err.printf("[gateway] item drop route to %s failed for %s: %s%n", owner.shardId(), entityId, e.getMessage());
                sendActionBar(player, Component.text("Item drop failed: " + owner.shardId()));
            }
        });
    }

    private DropMotion vanillaLikeDropMotion(Player player) {
        Pos position = player.getPosition();
        Vec direction = lookDirection(position.yaw(), position.pitch());
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double spreadX = random.nextDouble(-VANILLA_DROP_RANDOM_SPREAD, VANILLA_DROP_RANDOM_SPREAD);
        double spreadY = random.nextDouble(-VANILLA_DROP_RANDOM_SPREAD, VANILLA_DROP_RANDOM_SPREAD);
        double spreadZ = random.nextDouble(-VANILLA_DROP_RANDOM_SPREAD, VANILLA_DROP_RANDOM_SPREAD);
        double x = position.x() + direction.x() * VANILLA_DROP_FORWARD_OFFSET;
        double y = position.y() + PLAYER_EYE_HEIGHT_BLOCKS - 0.30D + direction.y() * 0.12D;
        double z = position.z() + direction.z() * VANILLA_DROP_FORWARD_OFFSET;
        double vx = direction.x() * VANILLA_DROP_FORWARD_VELOCITY + spreadX;
        double vy = direction.y() * VANILLA_DROP_FORWARD_VELOCITY + VANILLA_DROP_UPWARD_VELOCITY + spreadY;
        double vz = direction.z() * VANILLA_DROP_FORWARD_VELOCITY + spreadZ;
        return new DropMotion(x, y, z, vx, vy, vz);
    }

    private static Vec lookDirection(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRad);
        double x = -Math.sin(yawRad) * cosPitch;
        double y = -Math.sin(pitchRad);
        double z = Math.cos(yawRad) * cosPitch;
        return new Vec(x, y, z);
    }

    private void giveItemLocally(Player player, MeshEntitySnapshot snapshot) {
        ItemStack stack = itemStack(snapshot);
        if (stack == null || stack.isAir()) {
            return;
        }
        player.getInventory().addItemStack(stack);
    }

    private void removeHeldItems(Player player, Material expectedMaterial, int amount) {
        ItemStack held = player.getEquipment(EquipmentSlot.MAIN_HAND);
        if (held == null || held.isAir() || held.material() != expectedMaterial || held.amount() <= 0) {
            return;
        }
        int remaining = held.amount() - Math.max(1, amount);
        player.setEquipment(EquipmentSlot.MAIN_HAND, remaining <= 0 ? ItemStack.AIR : ItemStack.of(expectedMaterial, remaining));
    }

    private boolean canFitWholeItemStack(Player player, MeshEntitySnapshot snapshot) {
        ItemStack stack = itemStack(snapshot);
        if (stack == null || stack.isAir() || stack.material() == null || stack.amount() <= 0) {
            return false;
        }
        int remaining = stack.amount();
        int size = player.getInventory().getSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack current = player.getInventory().getItemStack(slot);
            if (current == null || current.isAir()) {
                remaining -= Math.min(64, remaining);
            } else if (current.material() == stack.material()) {
                remaining -= Math.max(0, 64 - current.amount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }

    private ItemStack itemStack(MeshEntitySnapshot snapshot) {
        Material material = materialFromKey(snapshot.item());
        if (material == null || material == Material.AIR) {
            return ItemStack.AIR;
        }
        return ItemStack.of(material, Math.max(1, snapshot.itemAmount()));
    }

    private Material materialFromKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.contains(":") ? key.toLowerCase() : "minecraft:" + key.toLowerCase();
        for (Material material : Material.values()) {
            if (material.key().asString().equals(normalized)) {
                return material;
            }
        }
        return null;
    }

    private static boolean isItemEntityType(String type) {
        return "minecraft:item".equalsIgnoreCase(type) || "item".equalsIgnoreCase(type) || "dropped_item".equalsIgnoreCase(type);
    }

    private static boolean isDropItemStatus(ClientPlayerDiggingPacket.Status status) {
        if (status == null) {
            return false;
        }
        String name = status.name();
        return "DROP_ITEM".equals(name) || "DROP_ITEM_STACK".equals(name);
    }

    private static boolean isDropStackStatus(ClientPlayerDiggingPacket.Status status) {
        return status != null && "DROP_ITEM_STACK".equals(status.name());
    }

    private boolean hasAnyPlayers() {
        for (String dimension : instances.dimensions()) {
            if (!instanceFor(dimension).getPlayers().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private InstanceContainer instanceFor(String dimension) {
        return instances.instance(dimension);
    }

    private void sendActionBar(Player player, Component message) {
        instanceFor(playerDimensions.dimension(player)).scheduleNextTick(inst -> player.sendActionBar(message));
    }

    private static Pos pos(MeshEntitySnapshot snapshot) {
        return new Pos(snapshot.x(), snapshot.y(), snapshot.z(), snapshot.yaw(), snapshot.pitch());
    }

    private static String trackKey(MeshEntitySnapshot snapshot) {
        return snapshot == null ? "minecraft:overworld:" : trackKey(snapshot.dimension(), snapshot.entityId());
    }

    private static String trackKey(String dimension, String entityId) {
        String normalizedDimension = com.servermesh.common.world.MeshDimension.normalize(dimension);
        return normalizedDimension + ":" + (entityId == null ? "" : entityId);
    }

    private record DropMotion(double x, double y, double z, double velocityX, double velocityY, double velocityZ) {}

    private static String normalizeType(String type) {
        return type == null || type.isBlank() ? FALLBACK_ENTITY_TYPE : type;
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        interactionExecutor.shutdownNow();
        handoffExecutor.shutdownNow();
        instance.scheduleNextTick(inst -> {
            for (Map.Entry<String, TrackedEntity> entry : tracked.entrySet()) {
                removeTracked(entry.getKey(), entry.getValue(), "gateway shutdown");
            }
        });
    }

    private record TrackedLookup(String meshEntityId, TrackedEntity trackedEntity) {}

    private record EntityAction(String action, String hand, double targetX, double targetY, double targetZ) {}

    private record RecentInteraction(long timeMillis) {}

    private static final class TrackedEntity {
        private volatile String shardId;
        private final String typeKey;
        private final Entity entity;
        private volatile long lastSeenMillis;
        private volatile MeshEntitySnapshot lastSnapshot;
        private volatile boolean attached;

        private TrackedEntity(String shardId, String typeKey, Entity entity, long lastSeenMillis, MeshEntitySnapshot lastSnapshot) {
            this.shardId = shardId;
            this.typeKey = typeKey;
            this.entity = entity;
            this.lastSeenMillis = lastSeenMillis;
            this.lastSnapshot = lastSnapshot;
        }
    }
}
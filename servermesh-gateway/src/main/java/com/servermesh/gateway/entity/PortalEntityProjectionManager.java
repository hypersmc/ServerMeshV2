package com.servermesh.gateway.entity;

import com.servermesh.common.entity.EntityStreamRequest;
import com.servermesh.common.entity.EntityStreamResponse;
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.GatewayPlayerSnapshots;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.portal.PortalPreviewManager;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.metadata.item.ItemEntityMeta;
import net.minestom.server.entity.metadata.other.FallingBlockMeta;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Visual-only through-portal entity projection.
 *
 * PortalPreviewManager already owns the per-player block projection from source
 * fake preview positions to target Paper positions. This manager reuses that
 * mapping to poll target-side entities, project their positions back through the
 * active portal view, and materialize per-viewer proxy entities in the source
 * Minestom instance.
 *
 * These projected entities are intentionally not authoritative and do not handle
 * attacks yet. They are a visibility foundation for the later fake-entity-id ->
 * real-target-entity-id interaction routing pass.
 */
public final class PortalEntityProjectionManager implements AutoCloseable {
    private static final String FALLBACK_ENTITY_TYPE = "minecraft:pig";
    private static final String PLAYER_PROXY_ENTITY_TYPE = "minecraft:player";

    private final GatewayConfig config;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final GatewayDimensionInstances instances;
    private final PlayerDimensionManager playerDimensions;
    private final PortalPreviewManager portalPreviewManager;
    private final ScheduledExecutorService liveScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-portal-player-projection-live");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService nodeScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-portal-entity-projection-dispatch");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService nodeQueryExecutor;
    private final Set<UUID> nodeQueryInFlight = ConcurrentHashMap.newKeySet();
    private final Map<ProjectionKey, ProjectedEntity> projected = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerVisualState> playerVisualStates = new ConcurrentHashMap<>();
    private final Map<UUID, LivePlayerPose> livePlayerPoses = new ConcurrentHashMap<>();
    private final Map<UUID, CachedNodeProjection> nodeProjectionCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Optional<Method>> sendPacketMethodCache = new ConcurrentHashMap<>();
    private final AtomicLong livePollCount = new AtomicLong();
    private final AtomicLong livePollNanos = new AtomicLong();
    private final AtomicLong nodeDispatchCount = new AtomicLong();
    private final AtomicLong nodeDispatchNanos = new AtomicLong();
    private final AtomicLong nodeQueryCount = new AtomicLong();
    private final AtomicLong nodeQueryNanos = new AtomicLong();
    private final AtomicLong nodeQueryBusySkipCount = new AtomicLong();
    private final AtomicInteger nodeQueryThreadCounter = new AtomicInteger();
    private final AtomicLong poseUpdateCount = new AtomicLong();
    private final AtomicLong playerPoseUnchangedCount = new AtomicLong();
    private final AtomicLong entityPoseUnchangedCount = new AtomicLong();
    private final AtomicLong playerPoseCoalescedCount = new AtomicLong();
    private final AtomicLong playerPoseAttachRetryCount = new AtomicLong();
    private final AtomicLong livePlayerCandidateCount = new AtomicLong();
    private final AtomicLong nodePlayerFallbackCount = new AtomicLong();
    private final AtomicLong nodePlayerSkippedLiveCount = new AtomicLong();
    private final AtomicLong wrongPortalSideRejectedCount = new AtomicLong();
    private volatile long lastPerformanceLogMillis;
    private volatile boolean closed;

    public PortalEntityProjectionManager(GatewayConfig config,
                                         MeshNodeClient shardClient,
                                         ShardHealthMonitor healthMonitor,
                                         GatewayDimensionInstances instances,
                                         PlayerDimensionManager playerDimensions,
                                         PortalPreviewManager portalPreviewManager) {
        this.config = Objects.requireNonNull(config, "config");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
        this.portalPreviewManager = Objects.requireNonNull(portalPreviewManager, "portalPreviewManager");
        int queryWorkers = Math.max(1, config.portalThroughEntityProjectionNodeQueryWorkers);
        this.nodeQueryExecutor = Executors.newFixedThreadPool(queryWorkers, runnable -> {
            Thread thread = new Thread(runnable,
                    "servermesh-portal-entity-node-query-" + nodeQueryThreadCounter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start() {
        if (!config.portalThroughEntityProjectionEnabled) {
            return;
        }
        long liveInterval = Math.max(50L, config.portalThroughPlayerProjectionLiveIntervalMillis);
        long nodeInterval = Math.max(liveInterval, config.portalThroughEntityProjectionNodePollIntervalMillis);
        liveScheduler.scheduleWithFixedDelay(this::safeLivePoll, 400L, liveInterval, TimeUnit.MILLISECONDS);
        nodeScheduler.scheduleWithFixedDelay(this::safeNodePoll, 400L, nodeInterval, TimeUnit.MILLISECONDS);
    }

    /**
     * Capture lightweight live player visual state from raw client packets.
     *
     * The authoritative position path is intentionally left on the older working
     * fake-player projection flow. This only records transient visual state that
     * Paper/player snapshots do not currently carry well enough for portal
     * projections: sneak/crouch, sprint, and arm swing/attack animation.
     */
    public void handlePlayerPacket(Player player, Object packet) {
        if (!config.portalThroughPlayerProjectionEnabled || !config.portalThroughPlayerProjectionVisualStateSyncEnabled) {
            return;
        }
        if (player == null || packet == null) {
            return;
        }
        String packetName = packet.getClass().getSimpleName();
        String action = reflectiveActionText(packet);
        String combined = ((packetName == null ? "" : packetName) + " " + (action == null ? "" : action)).toUpperCase(Locale.ROOT);
        if (combined.isBlank()) {
            return;
        }

        long now = System.currentTimeMillis();
        PlayerVisualState state = playerVisualStates.computeIfAbsent(player.getUuid(), ignored -> new PlayerVisualState());
        synchronized (state) {
            boolean changed = false;
            if (containsAny(combined, "START_SNEAK", "START_SHIFT", "PRESS_SHIFT", "SNEAKING_TRUE")) {
                state.sneaking = true;
                changed = true;
            }
            if (containsAny(combined, "STOP_SNEAK", "STOP_SHIFT", "RELEASE_SHIFT", "SNEAKING_FALSE")) {
                state.sneaking = false;
                changed = true;
            }
            if (containsAny(combined, "START_SPRINT", "SPRINTING_TRUE")) {
                state.sprinting = true;
                changed = true;
            }
            if (containsAny(combined, "STOP_SPRINT", "SPRINTING_FALSE")) {
                state.sprinting = false;
                changed = true;
            }
            if (isSwingOrAttackPacket(combined)) {
                state.lastSwingMillis = now;
                state.lastSwingOffHand = containsAny(combined, "OFF_HAND", "OFFHAND");
                changed = true;
            }
            if (changed) {
                state.lastUpdatedMillis = now;
            }
        }
    }

    /** Record the accepted gateway movement pose once, on the Minestom event thread. */
    public void recordLivePlayerPose(Player player, Pos pose) {
        if (player == null || pose == null || !config.portalThroughPlayerProjectionEnabled) {
            return;
        }
        livePlayerPoses.put(player.getUuid(), new LivePlayerPose(pose, System.currentTimeMillis()));
    }

    public void playerLeft(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUuid();
        playerVisualStates.remove(playerId);
        livePlayerPoses.remove(playerId);
        nodeProjectionCache.remove(playerId);
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            for (Map.Entry<ProjectionKey, ProjectedEntity> entry : projected.entrySet()) {
                if (entry.getKey().viewerId().equals(playerId)) {
                    removeProjected(entry.getKey(), entry.getValue(), "viewer left");
                }
            }
        });
    }

    private void safeLivePoll() {
        if (closed) {
            return;
        }
        long started = System.nanoTime();
        try {
            livePoll();
        } catch (Throwable t) {
            if (config.portalThroughEntityProjectionDebug) {
                System.err.printf(Locale.ROOT, "[gateway] portal live player projection poll failed: %s%n", t.getMessage());
                t.printStackTrace();
            }
        } finally {
            livePollCount.incrementAndGet();
            livePollNanos.addAndGet(System.nanoTime() - started);
        }
    }

    private void safeNodePoll() {
        if (closed) {
            return;
        }
        long started = System.nanoTime();
        try {
            dispatchNodePoll();
        } catch (Throwable t) {
            if (config.portalThroughEntityProjectionDebug) {
                System.err.printf(Locale.ROOT, "[gateway] portal node entity projection dispatch failed: %s%n", t.getMessage());
                t.printStackTrace();
            }
        } finally {
            nodeDispatchCount.incrementAndGet();
            nodeDispatchNanos.addAndGet(System.nanoTime() - started);
        }
    }

    /**
     * Fast path: project gateway-connected players only. Node-backed mobs and
     * fallback players are applied by the separate node query workers and are not
     * traversed or updated on this 50 ms path.
     */
    private void livePoll() {
        long now = System.currentTimeMillis();
        if (!config.portalThroughEntityProjectionEnabled) {
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> despawnMissing(Map.of(), now, true, ProjectionScope.ALL));
            return;
        }

        List<Player> players = List.copyOf(MinecraftServer.getConnectionManager().getOnlinePlayers());
        if (players.isEmpty()) {
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> despawnMissing(Map.of(), now, true, ProjectionScope.ALL));
            return;
        }

        Map<ProjectionKey, ProjectedSnapshot> visible = new HashMap<>();
        Set<UUID> activeViewerIds = new HashSet<>();
        int activeViewers = 0;
        for (Player player : players) {
            ActiveProjectionContext active = activeContext(player);
            if (active == null) {
                continue;
            }
            activeViewers++;
            activeViewerIds.add(player.getUuid());
            addGatewayLivePlayers(player, active.context(), active.owner(), active.sourceDimension(), visible);
        }

        int viewerCount = activeViewers;
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            applyVisible(visible, now, ProjectionScope.GATEWAY_LIVE_PLAYERS);
            removeInactiveViewerProjections(activeViewerIds);
        });
        maybeLogPerformance(now, viewerCount, visible.size());
    }

    /**
     * Lightweight dispatcher only. Slow node requests run on an isolated worker
     * pool with one in-flight refresh per viewer, then publish immutable cached
     * results and schedule only node-backed proxy updates on the Minestom thread.
     */
    private void dispatchNodePoll() {
        if (!config.portalThroughEntityProjectionEnabled) {
            nodeProjectionCache.clear();
            return;
        }
        Set<UUID> activeViewerIds = new HashSet<>();
        for (Player player : List.copyOf(MinecraftServer.getConnectionManager().getOnlinePlayers())) {
            ActiveProjectionContext active = activeContext(player);
            if (active == null) {
                continue;
            }
            UUID viewerId = player.getUuid();
            activeViewerIds.add(viewerId);
            if (!nodeQueryInFlight.add(viewerId)) {
                nodeQueryBusySkipCount.incrementAndGet();
                continue;
            }
            try {
                nodeQueryExecutor.execute(() -> refreshNodeProjection(player, active));
            } catch (RuntimeException rejected) {
                nodeQueryInFlight.remove(viewerId);
                if (!closed && config.portalThroughEntityProjectionDebug) {
                    System.err.printf(Locale.ROOT,
                            "[gateway] portal node query dispatch rejected for %s: %s%n",
                            player.getUsername(), rejected.getMessage());
                }
            }
        }
        nodeProjectionCache.keySet().removeIf(id -> !activeViewerIds.contains(id));
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> removeInactiveViewerProjections(activeViewerIds));
    }

    private void refreshNodeProjection(Player player, ActiveProjectionContext active) {
        long started = System.nanoTime();
        UUID viewerId = player == null ? null : player.getUuid();
        try {
            if (closed || player == null || !player.isOnline() || active == null) {
                return;
            }
            ActiveProjectionContext current = activeContext(player);
            if (current == null || !current.contextKey().equals(active.contextKey())) {
                return;
            }

            long now = System.currentTimeMillis();
            Map<ProjectionKey, ProjectedSnapshot> visible = new HashMap<>();
            EntityStreamResponse response = shardClient.entitiesNear(active.owner(), new EntityStreamRequest(
                    active.context().targetDimension(),
                    active.context().targetCenterX(),
                    active.context().targetCenterY(),
                    active.context().targetCenterZ(),
                    Math.max(1.0D, config.portalThroughEntityProjectionQueryRadiusBlocks)
            ));
            if (response != null && response.entities() != null) {
                for (MeshEntitySnapshot snapshot : response.entities()) {
                    if (snapshot == null || snapshot.entityId() == null || snapshot.entityId().isBlank()) {
                        continue;
                    }
                    ProjectedPose pose = project(player, active.context(), snapshot);
                    if (pose == null) {
                        continue;
                    }
                    ProjectionKey key = new ProjectionKey(player.getUuid(), MeshDimension.normalize(snapshot.dimension()), snapshot.entityId());
                    visible.put(key, new ProjectedSnapshot(
                            player.getUuid(),
                            active.sourceDimension(),
                            active.owner().shardId(),
                            snapshot,
                            pose,
                            ProjectionSource.NODE_ENTITY));
                }
            }

            if (config.portalThroughPlayerProjectionNodeFallbackEnabled) {
                Set<UUID> gatewayLiveTargetIds = gatewayLivePlayerIds(active.context().targetDimension());
                addProjectedNodePlayers(player, active.context(), active.owner(), active.sourceDimension(), visible, gatewayLiveTargetIds);
            }

            Map<ProjectionKey, ProjectedSnapshot> immutableVisible = Map.copyOf(visible);
            nodeProjectionCache.put(player.getUuid(), new CachedNodeProjection(active.contextKey(), immutableVisible, now));
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                ActiveProjectionContext stillCurrent = activeContext(player);
                if (stillCurrent == null || !stillCurrent.contextKey().equals(active.contextKey())) {
                    return;
                }
                applyVisible(immutableVisible, now, ProjectionScope.NODE_BACKED);
            });
        } catch (Exception e) {
            if (config.portalThroughEntityProjectionDebug || config.portalPreviewDebug) {
                String username = player == null ? "unknown" : player.getUsername();
                String shardId = active == null || active.owner() == null ? "unknown" : active.owner().shardId();
                System.err.printf(Locale.ROOT,
                        "[gateway] portal entity projection query failed for %s via %s: %s%n",
                        username, shardId, e.getMessage());
            }
        } finally {
            if (viewerId != null) {
                nodeQueryInFlight.remove(viewerId);
            }
            nodeQueryCount.incrementAndGet();
            nodeQueryNanos.addAndGet(System.nanoTime() - started);
        }
    }

    private ActiveProjectionContext activeContext(Player player) {
        if (player == null || !player.isOnline()) {
            return null;
        }
        Optional<PortalPreviewManager.PortalEntityProjectionContext> contextOpt = portalPreviewManager.entityProjectionContextFor(player);
        if (contextOpt.isEmpty()) {
            return null;
        }
        PortalPreviewManager.PortalEntityProjectionContext context = contextOpt.get();
        ShardRoute owner = context.owner();
        if (owner == null || healthMonitor.isUnavailable(owner.shardId())) {
            return null;
        }
        String sourceDimension = MeshDimension.normalize(context.sourceDimension());
        if (!sourceDimension.equals(MeshDimension.normalize(playerDimensions.dimension(player)))) {
            return null;
        }
        ProjectionContextKey key = new ProjectionContextKey(
                context.portalKey(),
                sourceDimension,
                MeshDimension.normalize(context.targetDimension()),
                owner.shardId());
        return new ActiveProjectionContext(context, owner, sourceDimension, key);
    }

    private void addProjectedNodePlayers(Player viewer,
                                         PortalPreviewManager.PortalEntityProjectionContext context,
                                         ShardRoute owner,
                                         String sourceDimension,
                                         Map<ProjectionKey, ProjectedSnapshot> visible,
                                         Set<UUID> gatewayLiveTargetIds) throws java.io.IOException, InterruptedException {
        if (!config.portalThroughPlayerProjectionEnabled || viewer == null || context == null || owner == null || visible == null) {
            return;
        }
        PlayerStreamResponse response = shardClient.playersNear(owner, new PlayerStreamRequest(
                context.targetDimension(),
                context.targetCenterX(),
                context.targetCenterY(),
                context.targetCenterZ(),
                Math.max(1.0D, config.portalThroughEntityProjectionQueryRadiusBlocks),
                config.portalThroughPlayerProjectionIncludeShadows
        ));
        if (response != null && response.players() != null) {
            for (MeshPlayerSnapshot playerSnapshot : response.players()) {
                if (playerSnapshot == null || playerSnapshot.playerId() == null) {
                    continue;
                }
                if (gatewayLiveTargetIds != null && gatewayLiveTargetIds.contains(playerSnapshot.playerId())) {
                    nodePlayerSkippedLiveCount.incrementAndGet();
                    if (config.portalThroughEntityProjectionVerboseDebug) {
                        System.out.printf(Locale.ROOT,
                                "[gateway] skipped node player projection %s for %s: gateway-live is authoritative%n",
                                playerSnapshot.username(), viewer.getUsername());
                    }
                    continue;
                }
                nodePlayerFallbackCount.incrementAndGet();
                addProjectedPlayerSnapshot(viewer, context, owner, sourceDimension, visible, playerSnapshot, false);
            }
        }
    }

    /**
     * Project currently connected gateway players directly when they are already in
     * the target dimension. The Paper /players/near endpoint only knows about
     * authority/shadow snapshots and can legitimately be empty during fast handoff
     * or when the player is connected only through the gateway. This live fallback
     * makes through-portal player visibility match what the gateway actually knows
     * right now, while still keeping the projection visual-only.
     */
    private void addGatewayLivePlayers(Player viewer,
                                       PortalPreviewManager.PortalEntityProjectionContext context,
                                       ShardRoute owner,
                                       String sourceDimension,
                                       Map<ProjectionKey, ProjectedSnapshot> visible) {
        if (!config.portalThroughPlayerProjectionUseGatewayLivePlayers || viewer == null || context == null || owner == null) {
            return;
        }
        String targetDimension = MeshDimension.normalize(context.targetDimension());
        double radius = Math.max(1.0D, config.portalThroughEntityProjectionQueryRadiusBlocks);
        double radiusSq = radius * radius;
        for (Player target : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (target == null || !target.isOnline() || target.getUuid().equals(viewer.getUuid())) {
                continue;
            }
            if (!targetDimension.equals(MeshDimension.normalize(playerDimensions.dimension(target)))) {
                continue;
            }
            LivePlayerPose livePose = livePlayerPoses.get(target.getUuid());
            Pos targetPos = livePose != null && System.currentTimeMillis() - livePose.updatedAtMillis() <= 2000L
                    ? livePose.pose()
                    : target.getPosition();
            double dx = targetPos.x() - context.targetCenterX();
            double dy = targetPos.y() - context.targetCenterY();
            double dz = targetPos.z() - context.targetCenterZ();
            if (dx * dx + dy * dy + dz * dz > radiusSq) {
                continue;
            }
            updateVisualStateFromLivePlayer(target);
            MeshPlayerSnapshot snapshot = gatewayLivePlayerSnapshot(target, targetPos, owner.shardId(), targetDimension);
            livePlayerCandidateCount.incrementAndGet();
            addProjectedPlayerSnapshot(viewer, context, owner, sourceDimension, visible, snapshot, true);
        }
    }

    /**
     * Gateway-connected players are authoritative for portal projection while they
     * are online in the target dimension. Paper /players/near remains a fallback
     * only for players that are not currently known live by this gateway.
     */
    private Set<UUID> gatewayLivePlayerIds(String targetDimension) {
        String normalizedTarget = MeshDimension.normalize(targetDimension);
        Set<UUID> ids = new HashSet<>();
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            if (!normalizedTarget.equals(MeshDimension.normalize(playerDimensions.dimension(player)))) {
                continue;
            }
            ids.add(player.getUuid());
        }
        return ids;
    }

    private MeshPlayerSnapshot gatewayLivePlayerSnapshot(Player target, Pos targetPos, String ownerShardId, String targetDimension) {
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(
                target,
                targetPos,
                true,
                System.currentTimeMillis(),
                ownerShardId == null ? "gateway-live" : ownerShardId,
                targetDimension);
        return new MeshPlayerSnapshot(
                snapshot.playerId(),
                snapshot.username(),
                snapshot.sequence(),
                snapshot.dimension(),
                snapshot.pose(),
                snapshot.onGround(),
                snapshot.authorityShardId(),
                "gateway-live",
                "gateway-live",
                snapshot.health(),
                snapshot.maxHealth(),
                snapshot.food(),
                snapshot.saturation(),
                snapshot.absorption(),
                snapshot.armorPoints(),
                snapshot.armorToughness(),
                snapshot.gameMode(),
                snapshot.allowFlying(),
                snapshot.flying(),
                snapshot.experienceLevel(),
                snapshot.experienceProgress(),
                snapshot.alive(),
                snapshot.sentAtMillis());
    }

    private void addProjectedPlayerSnapshot(Player viewer,
                                            PortalPreviewManager.PortalEntityProjectionContext context,
                                            ShardRoute owner,
                                            String sourceDimension,
                                            Map<ProjectionKey, ProjectedSnapshot> visible,
                                            MeshPlayerSnapshot playerSnapshot,
                                            boolean gatewayLive) {
        if (playerSnapshot == null || playerSnapshot.playerId() == null) {
            return;
        }
        if (playerSnapshot.playerId().equals(viewer.getUuid())) {
            return;
        }
        if (!MeshDimension.normalize(context.targetDimension()).equals(MeshDimension.normalize(playerSnapshot.dimension()))) {
            return;
        }
        if (!playerSnapshot.alive() && !config.portalThroughPlayerProjectionShowDeadPlayers) {
            return;
        }
        String authorityShardId = playerSnapshot.authorityShardId();
        if (!gatewayLive && authorityShardId != null && !authorityShardId.isBlank() && healthMonitor.isUnavailable(authorityShardId)) {
            return;
        }
        ProjectedPose pose = projectPlayer(viewer, context, playerSnapshot);
        if (pose == null) {
            return;
        }
        MeshEntitySnapshot pseudo = playerAsEntitySnapshot(owner, playerSnapshot);
        ProjectionKey key = new ProjectionKey(viewer.getUuid(), MeshDimension.normalize(playerSnapshot.dimension()), pseudo.entityId());
        visible.put(key, new ProjectedSnapshot(
                viewer.getUuid(),
                sourceDimension,
                owner.shardId(),
                pseudo,
                pose,
                gatewayLive ? ProjectionSource.GATEWAY_LIVE_PLAYER : ProjectionSource.NODE_PLAYER_FALLBACK));
        if (config.portalThroughEntityProjectionVerboseDebug) {
            System.out.printf(Locale.ROOT,
                    "[gateway] portal projected player candidate %s for %s via %s (%s) at %.2f %.2f %.2f%n",
                    playerSnapshot.username(), viewer.getUsername(), owner.shardId(), gatewayLive ? "gateway-live" : "node-snapshot",
                    pose.x(), pose.y(), pose.z());
        }
    }

    private MeshEntitySnapshot playerAsEntitySnapshot(ShardRoute owner, MeshPlayerSnapshot playerSnapshot) {
        PlayerPose pose = playerSnapshot.pose();
        String username = playerSnapshot.username() == null || playerSnapshot.username().isBlank()
                ? playerSnapshot.playerId().toString()
                : playerSnapshot.username();
        String entityId = "portal-player:" + playerSnapshot.playerId();
        String type = config.portalThroughPlayerProjectionEntityType == null || config.portalThroughPlayerProjectionEntityType.isBlank()
                ? PLAYER_PROXY_ENTITY_TYPE
                : config.portalThroughPlayerProjectionEntityType;
        return new MeshEntitySnapshot(
                entityId,
                owner == null ? "" : owner.shardId(),
                playerSnapshot.dimension(),
                type,
                pose == null ? 0.0D : pose.x(),
                pose == null ? 0.0D : pose.y(),
                pose == null ? 0.0D : pose.z(),
                pose == null ? 0.0F : pose.yaw(),
                pose == null ? 0.0F : pose.pitch(),
                username
        );
    }

    private ProjectedPose projectPlayer(Player viewer,
                                        PortalPreviewManager.PortalEntityProjectionContext context,
                                        MeshPlayerSnapshot playerSnapshot) {
        if (playerSnapshot == null || playerSnapshot.pose() == null) {
            return null;
        }
        PlayerPose pose = playerSnapshot.pose();
        MeshEntitySnapshot pseudo = new MeshEntitySnapshot(
                "portal-player:" + playerSnapshot.playerId(),
                playerSnapshot.storedOnShardId(),
                playerSnapshot.dimension(),
                PLAYER_PROXY_ENTITY_TYPE,
                pose.x(),
                pose.y(),
                pose.z(),
                pose.yaw(),
                pose.pitch(),
                playerSnapshot.username()
        );
        return project(viewer, context, pseudo);
    }

    private ProjectedPose project(Player viewer,
                                  PortalPreviewManager.PortalEntityProjectionContext context,
                                  MeshEntitySnapshot snapshot) {
        if (viewer == null || context == null || snapshot == null || context.anchors() == null || context.anchors().isEmpty()) {
            return null;
        }
        PortalPreviewManager.PortalEntityProjectionAnchor nearest = null;
        double nearestSq = Double.MAX_VALUE;
        double targetPlaneXSum = 0.0D;
        double targetPlaneZSum = 0.0D;
        double sourcePlaneXSum = 0.0D;
        double sourcePlaneZSum = 0.0D;
        int planeSamples = 0;
        for (PortalPreviewManager.PortalEntityProjectionAnchor anchor : context.anchors()) {
            if (anchor == null) {
                continue;
            }
            double dx = snapshot.x() - anchor.targetX();
            double dy = snapshot.y() - anchor.targetY();
            double dz = snapshot.z() - anchor.targetZ();
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq < nearestSq) {
                nearestSq = distSq;
                nearest = anchor;
            }

            // Each anchor is a source/target preview pair at a known depth behind
            // its portal plane. Subtracting normal * depth reconstructs the actual
            // source and target planes. Averaging avoids depending on whichever
            // block happened to be the nearest projection anchor.
            int anchorDepth = Math.max(1, anchor.depth());
            targetPlaneXSum += anchor.targetX() - context.targetNormalX() * anchorDepth;
            targetPlaneZSum += anchor.targetZ() - context.targetNormalZ() * anchorDepth;
            sourcePlaneXSum += anchor.sourceX() - context.sourceNormalX() * anchorDepth;
            sourcePlaneZSum += anchor.sourceZ() - context.sourceNormalZ() * anchorDepth;
            planeSamples++;
        }
        if (nearest == null || planeSamples <= 0) {
            return null;
        }

        double targetPlaneX = targetPlaneXSum / planeSamples;
        double targetPlaneZ = targetPlaneZSum / planeSamples;
        double sourcePlaneX = sourcePlaneXSum / planeSamples;
        double sourcePlaneZ = sourcePlaneZSum / planeSamples;
        if (config.portalThroughEntityProjectionRequireTargetSide) {
            double targetSideDepth = (snapshot.x() - targetPlaneX) * context.targetNormalX()
                    + (snapshot.z() - targetPlaneZ) * context.targetNormalZ();
            double minimumDepth = Math.max(0.0D, config.portalThroughEntityProjectionTargetSideMarginBlocks);
            if (targetSideDepth < minimumDepth) {
                wrongPortalSideRejectedCount.incrementAndGet();
                return null;
            }
        }

        double maxAnchor = Math.max(1.0D, config.portalThroughEntityProjectionAnchorMaxDistanceBlocks);
        if (nearestSq > maxAnchor * maxAnchor) {
            return null;
        }

        double targetDx = snapshot.x() - nearest.targetX();
        double targetDy = snapshot.y() - nearest.targetY();
        double targetDz = snapshot.z() - nearest.targetZ();
        double through = targetDx * context.targetNormalX() + targetDz * context.targetNormalZ();
        double side = targetDx * context.targetLateralX() + targetDz * context.targetLateralZ();

        double sourceX = nearest.sourceX() + through * context.sourceNormalX() + side * context.sourceLateralX();
        double sourceY = nearest.sourceY() + targetDy;
        double sourceZ = nearest.sourceZ() + through * context.sourceNormalZ() + side * context.sourceLateralZ();

        if (config.portalThroughEntityProjectionRequireTargetSide) {
            double sourceSideDepth = (sourceX - sourcePlaneX) * context.sourceNormalX()
                    + (sourceZ - sourcePlaneZ) * context.sourceNormalZ();
            double minimumDepth = Math.max(0.0D, config.portalThroughEntityProjectionTargetSideMarginBlocks);
            if (sourceSideDepth < minimumDepth) {
                wrongPortalSideRejectedCount.incrementAndGet();
                return null;
            }
        }

        double viewRadius = Math.max(1.0D, config.portalThroughEntityProjectionViewRadiusBlocks);
        Pos playerPos = viewer.getPosition();
        double dx = playerPos.x() - sourceX;
        double dy = playerPos.y() - sourceY;
        double dz = playerPos.z() - sourceZ;
        if (dx * dx + dy * dy + dz * dz > viewRadius * viewRadius) {
            return null;
        }

        float yaw = mapYawFromTargetToSource(snapshot.yaw(), context);
        return new ProjectedPose(sourceX, sourceY, sourceZ, yaw, snapshot.pitch());
    }

    private float mapYawFromTargetToSource(float targetYaw, PortalPreviewManager.PortalEntityProjectionContext context) {
        double yawRadians = Math.toRadians(targetYaw);
        double targetX = -Math.sin(yawRadians);
        double targetZ = Math.cos(yawRadians);
        double through = targetX * context.targetNormalX() + targetZ * context.targetNormalZ();
        double side = targetX * context.targetLateralX() + targetZ * context.targetLateralZ();
        double sourceX = through * context.sourceNormalX() + side * context.sourceLateralX();
        double sourceZ = through * context.sourceNormalZ() + side * context.sourceLateralZ();
        if (Math.abs(sourceX) < 1.0E-6D && Math.abs(sourceZ) < 1.0E-6D) {
            return targetYaw;
        }
        return (float) normalizeYawDegrees(Math.toDegrees(Math.atan2(-sourceX, sourceZ)));
    }

    private double normalizeYawDegrees(double yaw) {
        double result = yaw % 360.0D;
        if (result < -180.0D) {
            result += 360.0D;
        } else if (result > 180.0D) {
            result -= 360.0D;
        }
        return result;
    }

    private void applyVisible(Map<ProjectionKey, ProjectedSnapshot> visible, long now, ProjectionScope scope) {
        if (closed) {
            return;
        }
        for (Map.Entry<ProjectionKey, ProjectedSnapshot> entry : visible.entrySet()) {
            ProjectionKey key = entry.getKey();
            ProjectedSnapshot snapshot = entry.getValue();
            if (!scope.matches(snapshot.source())) {
                continue;
            }
            ProjectedEntity existing = projected.get(key);
            String typeKey = normalizeType(snapshot.snapshot().type());
            if (existing != null && !existing.typeKey().equals(typeKey)) {
                removeProjected(key, existing, "type changed");
                existing = null;
            }
            if (existing == null) {
                spawn(key, snapshot, typeKey, now);
            } else {
                update(existing, snapshot, now);
            }
        }
        despawnMissing(visible, now, false, scope);
    }

    private void spawn(ProjectionKey key, ProjectedSnapshot snapshot, String typeKey, long now) {
        boolean requestedPlayerProxy = isPlayerProxyType(typeKey);
        EntityType type = EntityType.fromKey(typeKey);
        if (type == null && requestedPlayerProxy) {
            typeKey = playerProxyFallbackType();
            type = EntityType.fromKey(typeKey);
            requestedPlayerProxy = false;
        }
        if (type == null) {
            type = EntityType.fromKey(FALLBACK_ENTITY_TYPE);
            typeKey = FALLBACK_ENTITY_TYPE;
            requestedPlayerProxy = false;
        }
        if (type == null) {
            return;
        }

        Entity entity = new Entity(type);
        boolean playerInfoRegistered = false;
        UUID playerInfoUuid = null;
        if (requestedPlayerProxy) {
            Player viewer = onlinePlayer(key.viewerId());
            playerInfoRegistered = registerFakePlayerProfile(viewer, entity, snapshot.snapshot());
            playerInfoUuid = entity.getUuid();
            if (!playerInfoRegistered) {
                // A vanilla client will not render a player-typed entity unless it has
                // player-info/profile data for that entity UUID. If the reflective packet
                // bridge cannot be created on this Minestom build, fall back to a visible
                // debug proxy instead of creating another invisible minecraft:player.
                typeKey = playerProxyFallbackType();
                type = EntityType.fromKey(typeKey);
                if (type == null) {
                    typeKey = FALLBACK_ENTITY_TYPE;
                    type = EntityType.fromKey(FALLBACK_ENTITY_TYPE);
                }
                if (type == null) {
                    return;
                }
                entity = new Entity(type);
                requestedPlayerProxy = false;
                playerInfoUuid = null;
            }
        }

        entity.setNoGravity(true);
        restrictEntityToViewer(entity, key.viewerId());
        applyEntitySpecificData(entity, snapshot.snapshot());
        applyName(entity, snapshot.snapshot());
        ProjectedEntity projectedEntity = new ProjectedEntity(
                key.viewerId(),
                snapshot.sourceDimension(),
                snapshot.shardId(),
                typeKey,
                entity,
                now,
                snapshot.snapshot(),
                snapshot.source(),
                playerInfoRegistered,
                playerInfoUuid);
        projected.put(key, projectedEntity);
        attach(projectedEntity, snapshot.pose());
        if (config.portalThroughEntityProjectionVerboseDebug) {
            System.out.printf(Locale.ROOT,
                    "[gateway] projected portal entity %s for viewer %s from %s as %s%s at %.2f %.2f %.2f%n",
                    key.entityId(), key.viewerId(), snapshot.shardId(), typeKey,
                    playerInfoRegistered ? " with fake-player profile" : "",
                    snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z());
        }
    }

    private void update(ProjectedEntity existing, ProjectedSnapshot snapshot, long now) {
        existing.lastSeenMillis(now);
        existing.shardId(snapshot.shardId());
        existing.source(snapshot.source());
        MeshEntitySnapshot previousSnapshot = existing.lastSnapshot();
        existing.lastSnapshot(snapshot.snapshot());
        if (visualMetadataChanged(previousSnapshot, snapshot.snapshot())) {
            applyEntitySpecificData(existing.entity(), snapshot.snapshot());
            applyName(existing.entity(), snapshot.snapshot());
        }
        boolean playerProjection = existing.playerInfoRegistered() && isPlayerProxyType(existing.typeKey());
        try {
            if (!existing.attached() || existing.entity().getInstance() == null) {
                attach(existing, snapshot.pose());
            } else if (playerProjection) {
                if (poseChanged(existing.lastPose(), snapshot.pose(), true)) {
                    queueProjectedPlayerPose(existing, snapshot.pose());
                } else {
                    playerPoseUnchangedCount.incrementAndGet();
                }
                applyProjectedPlayerVisualState(existing, snapshot.snapshot());
            } else if (poseChanged(existing.lastPose(), snapshot.pose(), false)) {
                Pos pos = toPos(snapshot.pose());
                existing.entity().teleport(pos).thenRun(() -> existing.lastPose(snapshot.pose()))
                        .exceptionally(error -> {
                            existing.attached(false);
                            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> attach(existing, snapshot.pose()));
                            return null;
                        });
            } else {
                entityPoseUnchangedCount.incrementAndGet();
            }
        } catch (RuntimeException error) {
            existing.attached(false);
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> attach(existing, snapshot.pose()));
        }
    }

    private boolean visualMetadataChanged(MeshEntitySnapshot previous, MeshEntitySnapshot next) {
        if (previous == null || next == null) {
            return true;
        }
        return !Objects.equals(previous.type(), next.type())
                || !Objects.equals(previous.customName(), next.customName())
                || !Objects.equals(previous.blockState(), next.blockState())
                || !Objects.equals(previous.item(), next.item())
                || previous.itemAmount() != next.itemAmount();
    }

    /**
     * Coalesce player teleports so two portal viewers cannot build a backlog of
     * asynchronous Entity#teleport calls. The working Minestom movement path is
     * preserved; only the newest pending pose is kept while one teleport is active.
     */
    private void queueProjectedPlayerPose(ProjectedEntity projectedEntity, ProjectedPose pose) {
        synchronized (projectedEntity) {
            projectedEntity.pendingPose(pose);
            if (projectedEntity.teleportInFlight()) {
                playerPoseCoalescedCount.incrementAndGet();
                return;
            }
            projectedEntity.teleportInFlight(true);
        }
        applyNextProjectedPlayerPose(projectedEntity);
    }

    private void applyNextProjectedPlayerPose(ProjectedEntity projectedEntity) {
        ProjectedPose pose;
        synchronized (projectedEntity) {
            pose = projectedEntity.pendingPose();
            projectedEntity.pendingPose(null);
            if (pose == null) {
                projectedEntity.teleportInFlight(false);
                return;
            }
        }
        if (!projectedEntity.attached() || projectedEntity.entity().getInstance() == null) {
            synchronized (projectedEntity) {
                projectedEntity.teleportInFlight(false);
            }
            playerPoseAttachRetryCount.incrementAndGet();
            attach(projectedEntity, pose);
            return;
        }
        try {
            projectedEntity.entity().teleport(toPos(pose)).whenComplete((ignored, error) ->
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        if (error != null) {
                            projectedEntity.attached(false);
                            synchronized (projectedEntity) {
                                projectedEntity.teleportInFlight(false);
                            }
                            playerPoseAttachRetryCount.incrementAndGet();
                            attach(projectedEntity, pose);
                            return;
                        }
                        projectedEntity.lastPose(pose);
                        poseUpdateCount.incrementAndGet();
                        sendProjectedPlayerHeadRotation(projectedEntity, pose);
                        boolean hasPending;
                        synchronized (projectedEntity) {
                            hasPending = projectedEntity.pendingPose() != null;
                            if (!hasPending) {
                                projectedEntity.teleportInFlight(false);
                            }
                        }
                        if (hasPending) {
                            applyNextProjectedPlayerPose(projectedEntity);
                        }
                    }));
        } catch (RuntimeException error) {
            projectedEntity.attached(false);
            synchronized (projectedEntity) {
                projectedEntity.teleportInFlight(false);
            }
            playerPoseAttachRetryCount.incrementAndGet();
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> attach(projectedEntity, pose));
        }
    }

    private boolean poseChanged(ProjectedPose previous, ProjectedPose next, boolean playerProjection) {
        if (previous == null || next == null) {
            return true;
        }
        double positionEpsilon = playerProjection
                ? Math.max(0.0D, config.portalThroughPlayerProjectionPositionEpsilonBlocks)
                : 0.001D;
        double dx = previous.x() - next.x();
        double dy = previous.y() - next.y();
        double dz = previous.z() - next.z();
        if (dx * dx + dy * dy + dz * dz > positionEpsilon * positionEpsilon) {
            return true;
        }
        double rotationEpsilon = playerProjection
                ? Math.max(0.0D, config.portalThroughPlayerProjectionRotationEpsilonDegrees)
                : 0.1D;
        return angleDistance(previous.yaw(), next.yaw()) > rotationEpsilon
                || Math.abs(previous.pitch() - next.pitch()) > rotationEpsilon;
    }

    private double angleDistance(float first, float second) {
        return Math.abs(normalizeYawDegrees(first - second));
    }

    private Pos toPos(ProjectedPose pose) {
        return new Pos(pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch());
    }

    private void attach(ProjectedEntity projectedEntity, ProjectedPose pose) {
        synchronized (projectedEntity) {
            if (projectedEntity.attached() || projectedEntity.attachInFlight()) {
                return;
            }
            projectedEntity.attachInFlight(true);
        }
        InstanceContainer instance = instances.instance(projectedEntity.sourceDimension());
        int chunkX = chunk(pose.x());
        int chunkZ = chunk(pose.z());
        if (instance.getChunk(chunkX, chunkZ) == null) {
            instance.loadChunk(chunkX, chunkZ).whenComplete((ignored, error) -> {
                synchronized (projectedEntity) {
                    projectedEntity.attachInFlight(false);
                }
            });
            return;
        }
        try {
            projectedEntity.entity().setInstance(instance, toPos(pose)).thenRun(() -> {
                        projectedEntity.attached(true);
                        projectedEntity.lastPose(pose);
                        synchronized (projectedEntity) {
                            projectedEntity.attachInFlight(false);
                        }
                        sendProjectedPlayerHeadRotation(projectedEntity, pose);
                    })
                    .exceptionally(error -> {
                        projectedEntity.attached(false);
                        synchronized (projectedEntity) {
                            projectedEntity.attachInFlight(false);
                        }
                        return null;
                    });
        } catch (RuntimeException error) {
            projectedEntity.attached(false);
            synchronized (projectedEntity) {
                projectedEntity.attachInFlight(false);
            }
        }
    }

    private void despawnMissing(Map<ProjectionKey, ProjectedSnapshot> visible,
                                long now,
                                boolean force,
                                ProjectionScope scope) {
        long entityGrace = Math.max(0L, config.portalThroughEntityProjectionMissingGraceMillis);
        long playerGrace = Math.max(0L, config.portalThroughPlayerProjectionMissingGraceMillis);
        for (Map.Entry<ProjectionKey, ProjectedEntity> entry : projected.entrySet()) {
            ProjectedEntity entity = entry.getValue();
            if (!scope.matches(entity.source())) {
                continue;
            }
            if (!force && visible.containsKey(entry.getKey())) {
                continue;
            }
            long grace = isPortalPlayerProjection(entry.getKey()) ? playerGrace : entityGrace;
            if (!force && now - entity.lastSeenMillis() <= grace) {
                continue;
            }
            removeProjected(entry.getKey(), entity, force ? "projection disabled" : "left portal projection");
        }
    }

    private void removeInactiveViewerProjections(Set<UUID> activeViewerIds) {
        for (Map.Entry<ProjectionKey, ProjectedEntity> entry : projected.entrySet()) {
            if (activeViewerIds.contains(entry.getKey().viewerId())) {
                continue;
            }
            removeProjected(entry.getKey(), entry.getValue(), "viewer no longer has active portal preview");
        }
    }

    private boolean isPortalPlayerProjection(ProjectionKey key) {
        return key != null && key.entityId() != null && key.entityId().startsWith("portal-player:");
    }

    private void removeProjected(ProjectionKey key, ProjectedEntity projectedEntity, String reason) {
        if (!projected.remove(key, projectedEntity)) {
            return;
        }
        projectedEntity.entity().remove();
        unregisterFakePlayerProfile(projectedEntity);
        if (config.portalThroughEntityProjectionVerboseDebug) {
            System.out.printf(Locale.ROOT,
                    "[gateway] removed projected portal entity %s for viewer %s (%s)%n",
                    key.entityId(), key.viewerId(), reason);
        }
    }

    private Player onlinePlayer(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (player != null && player.isOnline() && playerId.equals(player.getUuid())) {
                return player;
            }
        }
        return null;
    }

    private void updateVisualStateFromLivePlayer(Player player) {
        if (player == null || !config.portalThroughPlayerProjectionVisualStateSyncEnabled) {
            return;
        }
        long now = System.currentTimeMillis();
        PlayerVisualState state = playerVisualStates.computeIfAbsent(player.getUuid(), ignored -> new PlayerVisualState());
        synchronized (state) {
            if (now - state.lastSampledMillis < 250L) {
                return;
            }
            state.lastSampledMillis = now;
            Boolean sneaking = reflectiveBoolean(player, "isSneaking", "isSneak", "isCrouching");
            if (sneaking != null) {
                state.sneaking = sneaking;
            }
            Boolean sprinting = reflectiveBoolean(player, "isSprinting", "isSprint");
            if (sprinting != null) {
                state.sprinting = sprinting;
            }
            state.lastUpdatedMillis = now;
        }
    }

    private void applyProjectedPlayerVisualState(ProjectedEntity projectedEntity, MeshEntitySnapshot snapshot) {
        if (projectedEntity == null || snapshot == null || !projectedEntity.playerInfoRegistered() || !isPlayerProxyType(projectedEntity.typeKey())) {
            return;
        }
        UUID targetPlayerId = targetPlayerId(snapshot.entityId());
        if (targetPlayerId == null) {
            return;
        }
        PlayerVisualState state = playerVisualStates.get(targetPlayerId);
        if (state == null) {
            return;
        }
        boolean sneaking;
        boolean sprinting;
        long swingMillis;
        boolean offHand;
        synchronized (state) {
            sneaking = state.sneaking;
            sprinting = state.sprinting;
            swingMillis = state.lastSwingMillis;
            offHand = state.lastSwingOffHand;
        }
        if (projectedEntity.lastSneaking() == null || projectedEntity.lastSneaking() != sneaking) {
            applyProjectedSneaking(projectedEntity.entity(), sneaking);
            projectedEntity.lastSneaking(sneaking);
        }
        if (projectedEntity.lastSprinting() == null || projectedEntity.lastSprinting() != sprinting) {
            applyProjectedSprinting(projectedEntity.entity(), sprinting);
            projectedEntity.lastSprinting(sprinting);
        }
        if (swingMillis > 0L && swingMillis > projectedEntity.lastSwingSentMillis()) {
            sendProjectedPlayerSwing(projectedEntity, offHand);
            projectedEntity.lastSwingSentMillis(swingMillis);
        }
    }

    private UUID targetPlayerId(String entityId) {
        if (entityId == null || !entityId.startsWith("portal-player:")) {
            return null;
        }
        try {
            return UUID.fromString(entityId.substring("portal-player:".length()));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void applyProjectedSneaking(Entity entity, boolean sneaking) {
        if (entity == null) {
            return;
        }
        // Try direct entity API first, then metadata/pose APIs. This keeps the code
        // compatible across nearby Minestom packet/entity model changes.
        if (invokeBooleanSetter(entity, sneaking, "setSneaking", "setSneak", "setCrouching")) {
            return;
        }
        Object meta = reflectiveNoArg(entity, "getEntityMeta", "getMeta");
        if (invokeBooleanSetter(meta, sneaking, "setSneaking", "setSneak", "setCrouching")) {
            return;
        }
        applyProjectedPose(entity, sneaking ? "SNEAKING" : "STANDING", sneaking ? "CROUCHING" : "STANDING");
    }

    private void applyProjectedSprinting(Entity entity, boolean sprinting) {
        if (entity == null) {
            return;
        }
        if (invokeBooleanSetter(entity, sprinting, "setSprinting", "setSprint")) {
            return;
        }
        Object meta = reflectiveNoArg(entity, "getEntityMeta", "getMeta");
        invokeBooleanSetter(meta, sprinting, "setSprinting", "setSprint");
    }

    private void applyProjectedPose(Entity entity, String preferred, String fallback) {
        if (entity == null) {
            return;
        }
        for (Method method : entity.getClass().getMethods()) {
            if (!"setPose".equals(method.getName()) || method.getParameterCount() != 1 || !method.getParameterTypes()[0].isEnum()) {
                continue;
            }
            Object pose = enumConstant(method.getParameterTypes()[0], preferred);
            if (pose == null) {
                pose = enumConstant(method.getParameterTypes()[0], fallback);
            }
            if (pose == null) {
                continue;
            }
            try {
                method.invoke(entity, pose);
                return;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return;
            }
        }
    }

    private void sendProjectedPlayerSwing(ProjectedEntity projectedEntity, boolean offHand) {
        if (projectedEntity == null || !projectedEntity.playerInfoRegistered() || !isPlayerProxyType(projectedEntity.typeKey())) {
            return;
        }
        Player viewer = onlinePlayer(projectedEntity.viewerId());
        if (viewer == null) {
            return;
        }
        Object packet = createEntityAnimationPacket(projectedEntity.entity().getEntityId(), offHand);
        if (packet != null) {
            sendPacketReflectively(viewer, packet);
        }
    }

    private Object createEntityAnimationPacket(int entityId, boolean offHand) {
        String[] packetClasses = {
                "net.minestom.server.network.packet.server.play.EntityAnimationPacket",
                "net.minestom.server.network.packet.server.play.EntityAnimatePacket"
        };
        for (String className : packetClasses) {
            try {
                Class<?> packetClass = Class.forName(className);
                Constructor<?>[] constructors = packetClass.getDeclaredConstructors();
                java.util.Arrays.sort(constructors, (a, b) -> Integer.compare(b.getParameterCount(), a.getParameterCount()));
                for (Constructor<?> constructor : constructors) {
                    Object[] args = entityAnimationPacketArguments(constructor.getParameterTypes(), entityId, offHand);
                    if (args == null) {
                        continue;
                    }
                    try {
                        constructor.setAccessible(true);
                        return constructor.newInstance(args);
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Try next constructor.
                    }
                }
            } catch (ClassNotFoundException ignored) {
                // Try alternate packet name.
            }
        }
        return null;
    }

    private Object[] entityAnimationPacketArguments(Class<?>[] types, int entityId, boolean offHand) {
        if (types == null || types.length == 0) {
            return null;
        }
        Object[] args = new Object[types.length];
        int intIndex = 0;
        int byteIndex = 0;
        boolean hasAnimation = false;
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == int.class || type == Integer.class) {
                args[i] = intIndex++ == 0 ? entityId : (offHand ? 3 : 0);
                if (intIndex > 1) {
                    hasAnimation = true;
                }
            } else if (type == byte.class || type == Byte.class) {
                args[i] = (byte) (offHand ? 3 : 0);
                byteIndex++;
                hasAnimation = true;
            } else if (type.isEnum()) {
                Object animation = animationEnumConstant(type, offHand);
                if (animation == null) {
                    return null;
                }
                args[i] = animation;
                hasAnimation = true;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = offHand;
            } else if (type == short.class || type == Short.class) {
                args[i] = (short) (offHand ? 3 : 0);
                hasAnimation = true;
            } else if (!type.isPrimitive()) {
                args[i] = null;
            } else {
                return null;
            }
        }
        return intIndex > 0 && (hasAnimation || byteIndex > 0) ? args : null;
    }

    private Object animationEnumConstant(Class<?> enumClass, boolean offHand) {
        String[] preferred = offHand
                ? new String[]{"SWING_OFF_HAND", "SWING_OFFHAND", "OFF_HAND", "OFFHAND", "SWING_OFF_ARM"}
                : new String[]{"SWING_MAIN_HAND", "SWING_MAIN_ARM", "SWING_ARM", "MAIN_HAND", "ARM_SWING"};
        for (String name : preferred) {
            Object constant = enumConstant(enumClass, name);
            if (constant != null) {
                return constant;
            }
        }
        return firstEnumConstant(enumClass);
    }

    private String reflectiveActionText(Object packet) {
        if (packet == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        Class<?> type = packet.getClass();
        if (type.isRecord()) {
            for (java.lang.reflect.RecordComponent component : type.getRecordComponents()) {
                appendActionText(out, invokeAccessor(packet, component.getAccessor()));
            }
        }
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.getDeclaringClass() == Object.class) {
                continue;
            }
            String name = method.getName().toLowerCase(Locale.ROOT);
            if (name.equals("action") || name.contains("action") || name.contains("hand") || name.contains("sneak") || name.contains("sprint")) {
                appendActionText(out, invokeAccessor(packet, method));
            }
        }
        for (java.lang.reflect.Field field : type.getDeclaredFields()) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if (!name.contains("action") && !name.contains("hand") && !name.contains("sneak") && !name.contains("sprint")) {
                continue;
            }
            try {
                field.setAccessible(true);
                appendActionText(out, field.get(packet));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Ignore inaccessible packet internals.
            }
        }
        return out.toString();
    }

    private Object invokeAccessor(Object target, Method method) {
        try {
            method.setAccessible(true);
            return method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private void appendActionText(StringBuilder out, Object value) {
        if (out == null || value == null) {
            return;
        }
        if (value instanceof Enum<?> e) {
            out.append(' ').append(e.name());
            return;
        }
        if (value instanceof Boolean b) {
            out.append(' ').append(b ? "true" : "false");
            return;
        }
        out.append(' ').append(value);
    }

    private boolean isSwingOrAttackPacket(String combinedPacketAndAction) {
        String text = combinedPacketAndAction == null ? "" : combinedPacketAndAction;
        if (containsAny(text, "SWING", "ARM_SWING", "ANIMATION")) {
            return true;
        }
        return containsAny(text, "ATTACK") && !containsAny(text, "START_ATTACK", "STOP_ATTACK");
    }

    private boolean containsAny(String text, String... needles) {
        if (text == null || needles == null) {
            return false;
        }
        for (String needle : needles) {
            if (needle != null && !needle.isBlank() && text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private Boolean reflectiveBoolean(Object target, String... methodNames) {
        if (target == null || methodNames == null) {
            return null;
        }
        for (String name : methodNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            try {
                Method method = target.getClass().getMethod(name);
                if (method.getParameterCount() != 0) {
                    continue;
                }
                Object value = method.invoke(target);
                if (value instanceof Boolean b) {
                    return b;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try next method.
            }
        }
        return null;
    }

    private Object reflectiveNoArg(Object target, String... methodNames) {
        if (target == null || methodNames == null) {
            return null;
        }
        for (String name : methodNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            try {
                Method method = target.getClass().getMethod(name);
                if (method.getParameterCount() != 0) {
                    continue;
                }
                return method.invoke(target);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try next.
            }
        }
        return null;
    }

    private boolean invokeBooleanSetter(Object target, boolean value, String... methodNames) {
        if (target == null || methodNames == null) {
            return false;
        }
        for (String name : methodNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            try {
                Method method = target.getClass().getMethod(name, boolean.class);
                method.invoke(target, value);
                return true;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                try {
                    Method method = target.getClass().getMethod(name, Boolean.class);
                    method.invoke(target, value);
                    return true;
                } catch (ReflectiveOperationException | RuntimeException ignoredAgain) {
                    // Try next setter.
                }
            }
        }
        return false;
    }

    private void sendProjectedPlayerHeadRotation(ProjectedEntity projectedEntity, ProjectedPose pose) {
        if (projectedEntity == null || pose == null || !projectedEntity.playerInfoRegistered() || !isPlayerProxyType(projectedEntity.typeKey())) {
            return;
        }
        float lastYaw = projectedEntity.lastHeadYaw();
        double epsilon = Math.max(0.0D, config.portalThroughPlayerProjectionRotationEpsilonDegrees);
        if (!Float.isNaN(lastYaw) && angleDistance(lastYaw, pose.yaw()) <= epsilon) {
            return;
        }
        Player viewer = onlinePlayer(projectedEntity.viewerId());
        if (viewer == null) {
            return;
        }
        Object packet = createHeadLookPacket(projectedEntity.entity().getEntityId(), pose.yaw());
        if (packet != null && sendPacketReflectively(viewer, packet)) {
            projectedEntity.lastHeadYaw(pose.yaw());
        }
    }

    private Object createHeadLookPacket(int entityId, float yaw) {
        String[] packetClasses = {
                "net.minestom.server.network.packet.server.play.EntityHeadLookPacket",
                "net.minestom.server.network.packet.server.play.EntityHeadRotationPacket"
        };
        for (String className : packetClasses) {
            Object packet = createHeadAnglePacket(className, entityId, yaw);
            if (packet != null) {
                return packet;
            }
        }
        return null;
    }

    private Object createHeadAnglePacket(String className, int entityId, float yaw) {
        try {
            Class<?> packetClass = Class.forName(className);
            Constructor<?>[] constructors = packetClass.getDeclaredConstructors();
            java.util.Arrays.sort(constructors, (a, b) -> Integer.compare(b.getParameterCount(), a.getParameterCount()));
            for (Constructor<?> constructor : constructors) {
                Object[] args = headAnglePacketArguments(constructor.getParameterTypes(), entityId, yaw);
                if (args == null) {
                    continue;
                }
                try {
                    constructor.setAccessible(true);
                    return constructor.newInstance(args);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Try the next packet shape.
                }
            }
        } catch (ClassNotFoundException ignored) {
            return null;
        }
        return null;
    }

    private Object[] headAnglePacketArguments(Class<?>[] types, int entityId, float yaw) {
        if (types == null || types.length == 0) {
            return null;
        }
        Object[] args = new Object[types.length];
        int intIndex = 0;
        int byteIndex = 0;
        int floatIndex = 0;
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == int.class || type == Integer.class) {
                args[i] = intIndex++ == 0 ? entityId : 0;
            } else if (type == byte.class || type == Byte.class) {
                args[i] = byteIndex++ == 0 ? packedAngle(yaw) : (byte) 0;
            } else if (type == float.class || type == Float.class) {
                args[i] = floatIndex++ == 0 ? yaw : 0.0F;
            } else if (type == short.class || type == Short.class) {
                args[i] = (short) 0;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = true;
            } else {
                return null;
            }
        }
        return intIndex > 0 && (byteIndex > 0 || floatIndex > 0) ? args : null;
    }

    private byte packedAngle(float degrees) {
        return (byte) Math.floorMod((int) Math.floor(degrees * 256.0F / 360.0F), 256);
    }

    private boolean registerFakePlayerProfile(Player viewer, Entity entity, MeshEntitySnapshot snapshot) {
        if (viewer == null || entity == null || snapshot == null) {
            return false;
        }
        try {
            Object packet = createPlayerInfoUpdatePacket(entity.getUuid(), snapshot.customName(), snapshot);
            if (packet == null) {
                return false;
            }
            return sendPacketReflectively(viewer, packet);
        } catch (Throwable error) {
            if (config.portalThroughEntityProjectionDebug || config.portalPreviewDebug) {
                System.err.printf(Locale.ROOT,
                        "[gateway] failed to register portal fake-player profile for %s: %s%n",
                        snapshot.customName(), error.getMessage());
            }
            return false;
        }
    }

    private void unregisterFakePlayerProfile(ProjectedEntity projectedEntity) {
        if (projectedEntity == null || !projectedEntity.playerInfoRegistered() || projectedEntity.playerInfoUuid() == null) {
            return;
        }
        Player viewer = onlinePlayer(projectedEntity.viewerId());
        if (viewer == null) {
            return;
        }
        try {
            Object packet = createPlayerInfoRemovePacket(projectedEntity.playerInfoUuid());
            if (packet != null) {
                sendPacketReflectively(viewer, packet);
            }
        } catch (Throwable error) {
            if (config.portalThroughEntityProjectionDebug || config.portalPreviewDebug) {
                System.err.printf(Locale.ROOT,
                        "[gateway] failed to unregister portal fake-player profile %s: %s%n",
                        projectedEntity.playerInfoUuid(), error.getMessage());
            }
        }
    }

    private Object createPlayerInfoUpdatePacket(UUID uuid, String rawUsername, MeshEntitySnapshot snapshot) throws ReflectiveOperationException {
        Class<?> packetClass = Class.forName("net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket");
        Class<?> actionClass = nestedClass(packetClass, "Action");
        Class<?> entryClass = nestedClass(packetClass, "Entry");
        if (actionClass == null || entryClass == null) {
            return null;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        EnumSet actions = EnumSet.noneOf((Class) actionClass.asSubclass(Enum.class));
        addEnumIfPresent(actions, actionClass, "ADD_PLAYER");
        if (actions.isEmpty()) {
            addFirstEnum(actions, actionClass);
        }

        Object entry = createPlayerInfoEntry(entryClass, uuid, fakePlayerUsername(rawUsername), snapshot);
        if (entry == null) {
            return null;
        }
        List<?> entries = List.of(entry);

        for (Constructor<?> constructor : packetClass.getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length != 2) {
                continue;
            }
            if (!types[0].isAssignableFrom(actions.getClass()) && !Set.class.isAssignableFrom(types[0])) {
                continue;
            }
            if (!types[1].isAssignableFrom(entries.getClass()) && !List.class.isAssignableFrom(types[1])) {
                continue;
            }
            constructor.setAccessible(true);
            return constructor.newInstance(actions, entries);
        }
        return null;
    }

    private Class<?> nestedClass(Class<?> owner, String simpleName) {
        if (owner == null || simpleName == null) {
            return null;
        }
        for (Class<?> nested : owner.getDeclaredClasses()) {
            if (simpleName.equals(nested.getSimpleName())) {
                return nested;
            }
        }
        return null;
    }

    private Object createPlayerInfoEntry(Class<?> entryClass, UUID uuid, String username, MeshEntitySnapshot snapshot) {
        Constructor<?>[] constructors = entryClass.getDeclaredConstructors();
        // Prefer canonical/large constructors first; nested packet records can gain fields over time.
        java.util.Arrays.sort(constructors, (a, b) -> Integer.compare(b.getParameterCount(), a.getParameterCount()));
        for (Constructor<?> constructor : constructors) {
            if (Modifier.isPrivate(constructor.getModifiers())) {
                constructor.setAccessible(true);
            }
            Class<?>[] types = constructor.getParameterTypes();
            Object[] args = new Object[types.length];
            int stringIndex = 0;
            int intIndex = 0;
            int booleanIndex = 0;
            boolean unsupported = false;
            for (int i = 0; i < types.length; i++) {
                Class<?> type = types[i];
                Object value = valueForPlayerInfoEntryParameter(type, uuid, username, snapshot, stringIndex, intIndex, booleanIndex);
                if (value == UnsupportedParameter.INSTANCE) {
                    unsupported = true;
                    break;
                }
                if (type == String.class) stringIndex++;
                if (type == int.class || type == Integer.class) intIndex++;
                if (type == boolean.class || type == Boolean.class) booleanIndex++;
                args[i] = value;
            }
            if (unsupported) {
                continue;
            }
            try {
                constructor.setAccessible(true);
                return constructor.newInstance(args);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try the next shape; Minestom packet records changed several times across 1.20-1.21.
            }
        }
        return null;
    }

    private Object valueForPlayerInfoEntryParameter(Class<?> type,
                                                    UUID uuid,
                                                    String username,
                                                    MeshEntitySnapshot snapshot,
                                                    int stringIndex,
                                                    int intIndex,
                                                    int booleanIndex) {
        if (type == UUID.class) {
            return uuid;
        }
        if (type == String.class) {
            return username;
        }
        if (type == boolean.class || type == Boolean.class) {
            // first boolean is usually "listed"; later booleans are harmless visual flags such as hat visibility.
            return true;
        }
        if (type == int.class || type == Integer.class) {
            // first int is normally latency; later ints are list order / display priority.
            return 0;
        }
        if (type == long.class || type == Long.class) {
            return 0L;
        }
        if (type == byte.class || type == Byte.class) {
            return (byte) 0;
        }
        if (List.class.isAssignableFrom(type) || java.util.Collection.class.isAssignableFrom(type)) {
            return List.of();
        }
        if (Optional.class.isAssignableFrom(type)) {
            return Optional.empty();
        }
        if (type == Component.class || type.isAssignableFrom(Component.class)) {
            return Component.text(username);
        }
        if (looksLikeGameProfileType(type)) {
            Object profile = createGameProfile(type, uuid, username);
            return profile == null ? UnsupportedParameter.INSTANCE : profile;
        }
        if (type.isEnum()) {
            Object gameMode = enumConstant(type, gameModeName(snapshot));
            if (gameMode != null) {
                return gameMode;
            }
            Object survival = enumConstant(type, "SURVIVAL");
            if (survival != null) {
                return survival;
            }
            Object first = firstEnumConstant(type);
            return first == null ? UnsupportedParameter.INSTANCE : first;
        }
        if (!type.isPrimitive()) {
            // Chat/session/profile fields are nullable in current protocol variants.
            return null;
        }
        return UnsupportedParameter.INSTANCE;
    }

    private boolean looksLikeGameProfileType(Class<?> type) {
        if (type == null) {
            return false;
        }
        String name = type.getName().toLowerCase(Locale.ROOT);
        return name.endsWith("gameprofile") || name.contains(".gameprofile") || name.contains("profile");
    }

    private Object createGameProfile(Class<?> profileClass, UUID uuid, String username) {
        for (Constructor<?> constructor : profileClass.getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            Object[] args = new Object[types.length];
            boolean unsupported = false;
            for (int i = 0; i < types.length; i++) {
                Class<?> type = types[i];
                if (type == UUID.class) {
                    args[i] = uuid;
                } else if (type == String.class) {
                    args[i] = username;
                } else if (List.class.isAssignableFrom(type) || java.util.Collection.class.isAssignableFrom(type)) {
                    args[i] = List.of();
                } else if (Optional.class.isAssignableFrom(type)) {
                    args[i] = Optional.empty();
                } else if (type == boolean.class || type == Boolean.class) {
                    args[i] = false;
                } else if (type == int.class || type == Integer.class) {
                    args[i] = 0;
                } else if (!type.isPrimitive()) {
                    args[i] = null;
                } else {
                    unsupported = true;
                    break;
                }
            }
            if (unsupported) {
                continue;
            }
            try {
                constructor.setAccessible(true);
                return constructor.newInstance(args);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try another constructor/static factory below.
            }
        }
        for (Method method : profileClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (types.length < 2 || types.length > 3 || !profileClass.isAssignableFrom(method.getReturnType())) {
                continue;
            }
            Object[] args = new Object[types.length];
            boolean unsupported = false;
            for (int i = 0; i < types.length; i++) {
                Class<?> type = types[i];
                if (type == UUID.class) {
                    args[i] = uuid;
                } else if (type == String.class) {
                    args[i] = username;
                } else if (List.class.isAssignableFrom(type) || java.util.Collection.class.isAssignableFrom(type)) {
                    args[i] = List.of();
                } else {
                    unsupported = true;
                    break;
                }
            }
            if (unsupported) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(null, args);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try the next factory.
            }
        }
        return null;
    }

    private Object createPlayerInfoRemovePacket(UUID uuid) throws ReflectiveOperationException {
        Class<?> packetClass = Class.forName("net.minestom.server.network.packet.server.play.PlayerInfoRemovePacket");
        List<UUID> ids = List.of(uuid);
        for (Constructor<?> constructor : packetClass.getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length == 1 && (types[0].isAssignableFrom(ids.getClass()) || List.class.isAssignableFrom(types[0]) || java.util.Collection.class.isAssignableFrom(types[0]))) {
                constructor.setAccessible(true);
                return constructor.newInstance(ids);
            }
            if (types.length == 1 && types[0] == UUID[].class) {
                constructor.setAccessible(true);
                return constructor.newInstance((Object) new UUID[]{uuid});
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void addEnumIfPresent(EnumSet set, Class<?> enumClass, String name) {
        Object constant = enumConstant(enumClass, name);
        if (constant != null) {
            set.add((Enum) constant);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void addFirstEnum(EnumSet set, Class<?> enumClass) {
        Object constant = firstEnumConstant(enumClass);
        if (constant != null) {
            set.add((Enum) constant);
        }
    }

    private Object enumConstant(Class<?> enumClass, String name) {
        if (enumClass == null || name == null || !enumClass.isEnum()) {
            return null;
        }
        for (Object constant : enumClass.getEnumConstants()) {
            if (constant instanceof Enum<?> e && e.name().equalsIgnoreCase(name)) {
                return constant;
            }
        }
        return null;
    }

    private Object firstEnumConstant(Class<?> enumClass) {
        if (enumClass == null || !enumClass.isEnum()) {
            return null;
        }
        Object[] constants = enumClass.getEnumConstants();
        return constants == null || constants.length == 0 ? null : constants[0];
    }

    private boolean sendPacketReflectively(Player viewer, Object packet) {
        if (viewer == null || packet == null) {
            return false;
        }
        Optional<Method> cached = sendPacketMethodCache.computeIfAbsent(
                viewer.getClass(),
                this::resolveSendPacketMethod);
        Method method = cached.orElse(null);
        if (method == null || !method.getParameterTypes()[0].isAssignableFrom(packet.getClass())) {
            method = findCompatibleSendPacketMethod(viewer.getClass(), packet.getClass());
            if (method == null) {
                return false;
            }
            sendPacketMethodCache.put(viewer.getClass(), Optional.of(method));
        }
        try {
            method.invoke(viewer, packet);
            return true;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private Optional<Method> resolveSendPacketMethod(Class<?> viewerClass) {
        if (viewerClass == null) {
            return Optional.empty();
        }
        for (Method method : viewerClass.getMethods()) {
            if ("sendPacket".equals(method.getName()) && method.getParameterCount() == 1) {
                return Optional.of(method);
            }
        }
        return Optional.empty();
    }

    private Method findCompatibleSendPacketMethod(Class<?> viewerClass, Class<?> packetClass) {
        if (viewerClass == null || packetClass == null) {
            return null;
        }
        for (Method method : viewerClass.getMethods()) {
            if (!"sendPacket".equals(method.getName()) || method.getParameterCount() != 1) {
                continue;
            }
            if (method.getParameterTypes()[0].isAssignableFrom(packetClass)) {
                return method;
            }
        }
        return null;
    }

    private String fakePlayerUsername(String rawUsername) {
        String base = rawUsername == null || rawUsername.isBlank() ? "PortalPlayer" : rawUsername;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base.length() && out.length() < 16; i++) {
            char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                out.append(c);
            }
        }
        if (out.isEmpty()) {
            out.append("PortalPlayer");
        }
        return out.toString();
    }

    private String gameModeName(MeshEntitySnapshot snapshot) {
        if (snapshot == null || snapshot.entityId() == null || !snapshot.entityId().startsWith("portal-player:")) {
            return GameMode.SURVIVAL.name();
        }
        return GameMode.SURVIVAL.name();
    }

    private boolean isPlayerProxyType(String typeKey) {
        return typeKey != null && typeKey.equalsIgnoreCase(PLAYER_PROXY_ENTITY_TYPE);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void restrictEntityToViewer(Entity entity, UUID viewerId) {
        if (entity == null || viewerId == null) {
            return;
        }
        try {
            entity.getClass().getMethod("setAutoViewable", boolean.class).invoke(entity, true);
            Predicate<Player> rule = viewer -> viewer != null && viewer.getUuid().equals(viewerId);
            entity.getClass().getMethod("updateViewableRule", Predicate.class).invoke(entity, rule);
        } catch (Throwable ignored) {
            // If a Minestom build changes the viewable API, keep the visual MVP alive
            // instead of failing entity projection startup. The first follow-up pass can
            // specialize this once the exact local dependency surface is known.
        }
    }

    private void applyEntitySpecificData(Entity entity, MeshEntitySnapshot snapshot) {
        String type = normalizeType(snapshot.type());
        if ("minecraft:falling_block".equals(type)) {
            if (snapshot.blockState() == null || snapshot.blockState().isBlank()) {
                return;
            }
            Block block = Block.fromKey(snapshot.blockState());
            if (block == null) {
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

    private void applyName(Entity entity, MeshEntitySnapshot snapshot) {
        if (snapshot.customName() == null || snapshot.customName().isBlank()) {
            entity.setCustomNameVisible(false);
            return;
        }
        entity.setCustomName(Component.text(snapshot.customName()));
        entity.setCustomNameVisible(true);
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
        String normalized = key.contains(":") ? key.toLowerCase(Locale.ROOT) : "minecraft:" + key.toLowerCase(Locale.ROOT);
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

    private String playerProxyFallbackType() {
        String configured = config.portalThroughPlayerProjectionFallbackEntityType;
        if (configured != null && !configured.isBlank()) {
            return configured.contains(":") ? configured.toLowerCase(Locale.ROOT) : "minecraft:" + configured.toLowerCase(Locale.ROOT);
        }
        return "minecraft:armor_stand";
    }

    private void maybeLogPerformance(long now, int activeViewers, int visibleCount) {
        if (!config.portalThroughEntityProjectionDebug) {
            return;
        }
        long interval = Math.max(1000L, config.portalThroughEntityProjectionPerformanceLogIntervalMillis);
        if (now - lastPerformanceLogMillis < interval) {
            return;
        }
        lastPerformanceLogMillis = now;
        long liveCount = livePollCount.getAndSet(0L);
        long liveNanos = livePollNanos.getAndSet(0L);
        long nodeDispatches = nodeDispatchCount.getAndSet(0L);
        long nodeDispatchNanosValue = nodeDispatchNanos.getAndSet(0L);
        long nodeQueries = nodeQueryCount.getAndSet(0L);
        long nodeQueryNanosValue = nodeQueryNanos.getAndSet(0L);
        long nodeBusySkips = nodeQueryBusySkipCount.getAndSet(0L);
        long updates = poseUpdateCount.getAndSet(0L);
        long playerUnchanged = playerPoseUnchangedCount.getAndSet(0L);
        long entityUnchanged = entityPoseUnchangedCount.getAndSet(0L);
        long playerCoalesced = playerPoseCoalescedCount.getAndSet(0L);
        long playerAttachRetries = playerPoseAttachRetryCount.getAndSet(0L);
        long livePlayers = livePlayerCandidateCount.getAndSet(0L);
        long nodeFallbackPlayers = nodePlayerFallbackCount.getAndSet(0L);
        long nodePlayersSkippedLive = nodePlayerSkippedLiveCount.getAndSet(0L);
        long wrongSideRejected = wrongPortalSideRejectedCount.getAndSet(0L);
        double liveAverageMs = liveCount == 0L ? 0.0D : (liveNanos / 1_000_000.0D) / liveCount;
        double nodeDispatchAverageMs = nodeDispatches == 0L
                ? 0.0D
                : (nodeDispatchNanosValue / 1_000_000.0D) / nodeDispatches;
        double nodeQueryAverageMs = nodeQueries == 0L
                ? 0.0D
                : (nodeQueryNanosValue / 1_000_000.0D) / nodeQueries;
        PortalPreviewManager.PortalPreviewPerformanceStats previewStats = portalPreviewManager.drainPerformanceStats();
        System.out.printf(Locale.ROOT,
                "[gateway] portal projection perf viewers=%d liveVisible=%d proxies=%d liveAvg=%.2fms "
                        + "nodeDispatchAvg=%.2fms nodeQueryAvg=%.2fms nodeInFlight=%d nodeBusySkips=%d "
                        + "poseUpdates=%d playerUnchanged=%d playerCoalesced=%d attachRetries=%d "
                        + "entityUnchanged=%d livePlayers=%d nodeFallbackPlayers=%d nodePlayersSkippedLive=%d "
                        + "wrongSideRejected=%d%n",
                activeViewers, visibleCount, projected.size(), liveAverageMs,
                nodeDispatchAverageMs, nodeQueryAverageMs, nodeQueryInFlight.size(), nodeBusySkips,
                updates, playerUnchanged, playerCoalesced, playerAttachRetries,
                entityUnchanged, livePlayers, nodeFallbackPlayers, nodePlayersSkippedLive, wrongSideRejected);
        System.out.printf(Locale.ROOT,
                "[gateway] portal preview perf active=%d refreshes=%d considered=%d changed=%d unchanged=%d "
                        + "restored=%d noops=%d batches=%d blockPackets=%d maskKeepalives=%d maskSuppressed=%d%n",
                previewStats.activePreviews(), previewStats.refreshes(), previewStats.blocksConsidered(),
                previewStats.blocksChanged(), previewStats.blocksUnchanged(), previewStats.blocksRestored(),
                previewStats.noopRefreshes(), previewStats.sendBatches(), previewStats.blockPackets(),
                previewStats.surfaceMaskKeepalives(), previewStats.surfaceMaskSuppressed());
    }

    private static String normalizeType(String type) {
        return type == null || type.isBlank() ? FALLBACK_ENTITY_TYPE : type;
    }

    private static int chunk(double coordinate) {
        return Math.floorDiv((int) Math.floor(coordinate), Chunk.CHUNK_SIZE_X);
    }

    @Override
    public void close() {
        closed = true;
        liveScheduler.shutdownNow();
        nodeScheduler.shutdownNow();
        nodeQueryExecutor.shutdownNow();
        nodeQueryInFlight.clear();
        nodeProjectionCache.clear();
        livePlayerPoses.clear();
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            for (Map.Entry<ProjectionKey, ProjectedEntity> entry : projected.entrySet()) {
                removeProjected(entry.getKey(), entry.getValue(), "gateway shutdown");
            }
        });
    }

    private record ProjectionKey(UUID viewerId, String targetDimension, String entityId) {}

    private record ProjectionContextKey(String portalKey,
                                        String sourceDimension,
                                        String targetDimension,
                                        String shardId) {}

    private record ActiveProjectionContext(PortalPreviewManager.PortalEntityProjectionContext context,
                                           ShardRoute owner,
                                           String sourceDimension,
                                           ProjectionContextKey contextKey) {}

    private record CachedNodeProjection(ProjectionContextKey contextKey,
                                        Map<ProjectionKey, ProjectedSnapshot> visible,
                                        long updatedAtMillis) {}

    private record LivePlayerPose(Pos pose, long updatedAtMillis) {}

    private record ProjectedSnapshot(UUID viewerId,
                                     String sourceDimension,
                                     String shardId,
                                     MeshEntitySnapshot snapshot,
                                     ProjectedPose pose,
                                     ProjectionSource source) {}

    private record ProjectedPose(double x, double y, double z, float yaw, float pitch) {}

    private static final class ProjectedEntity {
        private final UUID viewerId;
        private final String sourceDimension;
        private volatile String shardId;
        private final String typeKey;
        private final Entity entity;
        private volatile long lastSeenMillis;
        private volatile MeshEntitySnapshot lastSnapshot;
        private volatile ProjectionSource source;
        private volatile boolean attached;
        private volatile boolean attachInFlight;
        private volatile boolean teleportInFlight;
        private volatile ProjectedPose pendingPose;
        private volatile ProjectedPose lastPose;
        private final boolean playerInfoRegistered;
        private final UUID playerInfoUuid;
        private volatile Boolean lastSneaking;
        private volatile Boolean lastSprinting;
        private volatile long lastSwingSentMillis;
        private volatile float lastHeadYaw = Float.NaN;

        private ProjectedEntity(UUID viewerId,
                                String sourceDimension,
                                String shardId,
                                String typeKey,
                                Entity entity,
                                long lastSeenMillis,
                                MeshEntitySnapshot lastSnapshot,
                                ProjectionSource source,
                                boolean playerInfoRegistered,
                                UUID playerInfoUuid) {
            this.viewerId = viewerId;
            this.sourceDimension = sourceDimension;
            this.shardId = shardId;
            this.typeKey = typeKey;
            this.entity = entity;
            this.lastSeenMillis = lastSeenMillis;
            this.lastSnapshot = lastSnapshot;
            this.source = source;
            this.playerInfoRegistered = playerInfoRegistered;
            this.playerInfoUuid = playerInfoUuid;
        }

        private UUID viewerId() { return viewerId; }
        private String sourceDimension() { return sourceDimension; }
        private String shardId() { return shardId; }
        private void shardId(String shardId) { this.shardId = shardId; }
        private String typeKey() { return typeKey; }
        private Entity entity() { return entity; }
        private long lastSeenMillis() { return lastSeenMillis; }
        private void lastSeenMillis(long lastSeenMillis) { this.lastSeenMillis = lastSeenMillis; }
        private MeshEntitySnapshot lastSnapshot() { return lastSnapshot; }
        private void lastSnapshot(MeshEntitySnapshot lastSnapshot) { this.lastSnapshot = lastSnapshot; }
        private ProjectionSource source() { return source; }
        private void source(ProjectionSource source) { this.source = source; }
        private boolean attached() { return attached; }
        private void attached(boolean attached) { this.attached = attached; }
        private boolean attachInFlight() { return attachInFlight; }
        private void attachInFlight(boolean attachInFlight) { this.attachInFlight = attachInFlight; }
        private boolean teleportInFlight() { return teleportInFlight; }
        private void teleportInFlight(boolean teleportInFlight) { this.teleportInFlight = teleportInFlight; }
        private ProjectedPose pendingPose() { return pendingPose; }
        private void pendingPose(ProjectedPose pendingPose) { this.pendingPose = pendingPose; }
        private ProjectedPose lastPose() { return lastPose; }
        private void lastPose(ProjectedPose lastPose) { this.lastPose = lastPose; }
        private boolean playerInfoRegistered() { return playerInfoRegistered; }
        private UUID playerInfoUuid() { return playerInfoUuid; }
        private Boolean lastSneaking() { return lastSneaking; }
        private void lastSneaking(Boolean lastSneaking) { this.lastSneaking = lastSneaking; }
        private Boolean lastSprinting() { return lastSprinting; }
        private void lastSprinting(Boolean lastSprinting) { this.lastSprinting = lastSprinting; }
        private long lastSwingSentMillis() { return lastSwingSentMillis; }
        private void lastSwingSentMillis(long lastSwingSentMillis) { this.lastSwingSentMillis = lastSwingSentMillis; }
        private float lastHeadYaw() { return lastHeadYaw; }
        private void lastHeadYaw(float lastHeadYaw) { this.lastHeadYaw = lastHeadYaw; }
    }

    private static final class PlayerVisualState {
        private boolean sneaking;
        private boolean sprinting;
        private long lastSwingMillis;
        private boolean lastSwingOffHand;
        private long lastUpdatedMillis;
        private long lastSampledMillis;
    }

    private enum ProjectionSource {
        GATEWAY_LIVE_PLAYER,
        NODE_PLAYER_FALLBACK,
        NODE_ENTITY
    }

    private enum ProjectionScope {
        GATEWAY_LIVE_PLAYERS {
            @Override
            boolean matches(ProjectionSource source) {
                return source == ProjectionSource.GATEWAY_LIVE_PLAYER;
            }
        },
        NODE_BACKED {
            @Override
            boolean matches(ProjectionSource source) {
                return source == ProjectionSource.NODE_ENTITY || source == ProjectionSource.NODE_PLAYER_FALLBACK;
            }
        },
        ALL {
            @Override
            boolean matches(ProjectionSource source) {
                return true;
            }
        };

        abstract boolean matches(ProjectionSource source);
    }

    private enum UnsupportedParameter {
        INSTANCE
    }
}

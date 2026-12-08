package com.servermesh.gateway.player;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.chunk.ChunkSnapshotApplier;
import com.servermesh.gateway.chunk.InterestWindowStreamer;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.entity.PortalEntityProjectionManager;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.AuthorityHoldChunkGenerator;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.network.packet.server.play.ChunkBatchFinishedPacket;
import net.minestom.server.network.packet.server.play.ChunkBatchStartPacket;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Shared authority-unavailable hold used for both reconnect and live shard loss.
 *
 * A held player's exact pre-failure position remains authoritative. Movement/gameplay packets and
 * persistence are blocked by the gateway event flow, gravity and damage are disabled, and the
 * player is moved into a gateway-only holding instance so real shard chunks can be cleared safely.
 * Release requires cached ONLINE state, a direct Paper health response, and successful authoritative
 * snapshots for the center plus nearby collision chunks.
 */
public final class PlayerSafeJoinManager implements ShardHealthMonitor.Listener, AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final ShardHealthMonitor healthMonitor;
    private final MeshNodeClient shardClient;
    private final GatewayDimensionInstances instances;
    private final InterestWindowStreamer streamer;
    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private final PlayerPersistenceStore persistenceStore;
    private final PortalEntityProjectionManager portalProjectionManager;
    private final PlayerVisibilityManager visibilityManager;
    private final Map<UUID, PendingHold> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, InitialPreflight> initialPreflightByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, LoginTrace> loginTraceByPlayer = new ConcurrentHashMap<>();
    private volatile Consumer<Player> holdListener = ignored -> { };
    private volatile Consumer<Player> releaseListener = ignored -> { };
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-authority-hold-check");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService chunkWorker = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-authority-hold-chunk");
        thread.setDaemon(true);
        return thread;
    });

    public PlayerSafeJoinManager(GatewayConfig config,
                                 RegionDirectory directory,
                                 ShardHealthMonitor healthMonitor,
                                 MeshNodeClient shardClient,
                                 GatewayDimensionInstances instances,
                                 InterestWindowStreamer streamer,
                                 AuthorityRouter authorityRouter,
                                 PlayerDimensionManager playerDimensions,
                                 PlayerPersistenceStore persistenceStore,
                                 PortalEntityProjectionManager portalProjectionManager,
                                 PlayerVisibilityManager visibilityManager) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.streamer = Objects.requireNonNull(streamer, "streamer");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
        this.persistenceStore = Objects.requireNonNull(persistenceStore, "persistenceStore");
        this.portalProjectionManager = Objects.requireNonNull(portalProjectionManager, "portalProjectionManager");
        this.visibilityManager = Objects.requireNonNull(visibilityManager, "visibilityManager");
    }

    public void start() {
        long interval = Math.max(100L, config.safeJoinCheckIntervalMillis);
        scheduler.scheduleWithFixedDelay(this::safeCheckAll, interval, interval, TimeUnit.MILLISECONDS);
    }

    public void setHoldListener(Consumer<Player> holdListener) {
        this.holdListener = holdListener == null ? ignored -> { } : holdListener;
    }

    public void setReleaseListener(Consumer<Player> releaseListener) {
        this.releaseListener = releaseListener == null ? ignored -> { } : releaseListener;
    }

    /**
     * Preflight used during Minestom's configuration phase. When this returns true the player must
     * spawn in the local holding instance, otherwise an unavailable shard can leave the vanilla
     * client indefinitely on "Loading terrain" before PlayerSpawnEvent can establish the hold.
     */
    public boolean shouldSpawnInHold(Player player, String dimension, Pos desiredPosition) {
        if (player == null || desiredPosition == null || !config.safeJoinWhenPersistedShardUnavailable) {
            return false;
        }
        String normalizedDimension = MeshDimension.normalize(dimension);
        LoginTrace trace = new LoginTrace(System.currentTimeMillis(), System.nanoTime(), normalizedDimension, desiredPosition);
        loginTraceByPlayer.put(player.getUuid(), trace);
        logLoginStage(player, trace, "configuration-entered",
                "desiredPosition=" + formatPos(desiredPosition));

        ShardRoute owner = directory.ownerForBlock(normalizedDimension, desiredPosition.x(), desiredPosition.z());
        ProbeResult probe = probeConfigurationReadiness(owner);
        Pos clientHoldPosition = probe.ready() ? null : holdingPosition(player, normalizedDimension, desiredPosition);
        GatewayDimensionInstances.HoldSpawnReadiness holdReadiness = null;
        if (clientHoldPosition != null) {
            holdReadiness = instances.prepareHoldSpawn(normalizedDimension, clientHoldPosition);
            logLoginStage(player, trace, "hold-chunks-ready",
                    "owner=" + owner.shardId()
                            + " requiredChunks=" + holdReadiness.requiredChunks()
                            + " loadedChunks=" + holdReadiness.loadedChunks()
                            + " missingBefore=" + holdReadiness.missingBefore()
                            + " relitChunks=" + holdReadiness.relitChunks()
                            + " cachedChunkPackets=" + holdReadiness.cachedChunkPackets()
                            + " prepareElapsed=" + holdReadiness.elapsedMillis() + "ms");
        }
        initialPreflightByPlayer.put(player.getUuid(), new InitialPreflight(
                normalizedDimension, desiredPosition, clientHoldPosition, owner, probe));
        boolean holdRequired = !probe.ready();
        player.setAutoViewable(!holdRequired);
        logProbe("configuration", player, owner, desiredPosition, "initial-spawn-preflight", probe);
        logLoginStage(player, trace, "configuration-preflight-complete",
                "owner=" + owner.shardId() + " holdRequired=" + holdRequired + " probe=" + probe.detail);
        return holdRequired;
    }

    public void configurationInstanceSelected(Player player, boolean holdSelected, String dimension, Pos spawnPosition) {
        if (player == null) {
            return;
        }
        LoginTrace trace = loginTraceByPlayer.get(player.getUuid());
        if (trace == null) {
            trace = new LoginTrace(System.currentTimeMillis(), System.nanoTime(),
                    MeshDimension.normalize(dimension), spawnPosition);
            loginTraceByPlayer.put(player.getUuid(), trace);
        }
        logLoginStage(player, trace, "spawning-instance-selected",
                "instance=" + (holdSelected ? "authority-hold" : "mesh")
                        + " respawnPoint=" + formatPos(player.getRespawnPoint()));
        LoginTrace selectedTrace = trace;
        long warningDelay = Math.max(250L, config.authorityHoldFirstSpawnWarningMillis);
        scheduler.schedule(() -> {
            if (loginTraceByPlayer.get(player.getUuid()) == selectedTrace && player.isOnline()) {
                logLoginStage(player, selectedTrace, "first-spawn-pending",
                        "instance=" + (holdSelected ? "authority-hold" : "mesh")
                                + " warning=configuration-to-play-not-complete");
            }
        }, warningDelay, TimeUnit.MILLISECONDS);
    }

    public void firstSpawnObserved(Player player) {
        if (player == null) {
            return;
        }
        LoginTrace trace = loginTraceByPlayer.remove(player.getUuid());
        if (trace == null) {
            System.out.printf("[gateway] login-stage player=%s stage=first-spawn timestamp=%d elapsed=unknown instance=%s%n",
                    player.getUsername(), System.currentTimeMillis(), describeInstance(player));
            return;
        }
        long elapsedMillis = elapsedMillis(trace);
        String severity = elapsedMillis > Math.max(250L, config.authorityHoldFirstSpawnWarningMillis)
                ? " warning=slow-first-spawn"
                : "";
        logLoginStage(player, trace, "first-spawn",
                "instance=" + describeInstance(player) + severity);
    }

    /**
     * Returns the fixed spawn point inside the shared gateway-only hold world. The backing terrain
     * is pre-generated once by GatewayDimensionInstances, so this method never performs a
     * blocking chunk-generation loop during login.
     */
    public Pos holdingPosition(Player player, String dimension, Pos protectedPosition) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(protectedPosition, "protectedPosition");
        instances.holdInstance(dimension);
        return new Pos(AuthorityHoldChunkGenerator.SPAWN_X, AuthorityHoldChunkGenerator.SPAWN_Y,
                AuthorityHoldChunkGenerator.SPAWN_Z, protectedPosition.yaw(), protectedPosition.pitch());
    }

    /**
     * Performs a direct readiness check even when cached health says ONLINE. This specifically
     * prevents a stale cached heartbeat from releasing a reconnecting player onto unavailable Paper.
     *
     * @return true when normal first-spawn initialization must be deferred.
     */
    public boolean beginIfNeeded(Player player,
                                 String dimension,
                                 Pos desiredPosition,
                                 String gameMode,
                                 boolean allowFlying,
                                 boolean flying) {
        if (player == null || desiredPosition == null || !config.safeJoinWhenPersistedShardUnavailable) {
            return false;
        }
        String normalizedDimension = MeshDimension.normalize(dimension);
        InitialPreflight preflight = initialPreflightByPlayer.remove(player.getUuid());
        boolean matchingPreflight = preflight != null && preflight.matches(normalizedDimension, desiredPosition);
        ShardRoute owner = matchingPreflight
                ? preflight.owner
                : directory.ownerForBlock(normalizedDimension, desiredPosition.x(), desiredPosition.z());
        ProbeResult probe = matchingPreflight
                ? preflight.probe
                : probeInitialReadiness(owner, normalizedDimension, desiredPosition);
        logProbe("initial", player, owner, desiredPosition,
                matchingPreflight ? "configuration-preflight-reused" : "reconnect-readiness", probe);
        if (probe.ready()) {
            return false;
        }
        Pos clientHoldPosition = matchingPreflight && preflight.clientHoldPosition != null
                ? preflight.clientHoldPosition
                : holdingPosition(player, normalizedDimension, desiredPosition);

        PendingHold pending = new PendingHold(
                player,
                normalizedDimension,
                desiredPosition,
                clientHoldPosition,
                owner,
                GatewayPlayerSnapshots.normalizeGameMode(gameMode),
                allowFlying,
                flying,
                System.currentTimeMillis(),
                HoldKind.INITIAL_JOIN,
                "initial-readiness-failed:" + probe.summary()
        );
        return registerHold(pending);
    }

    public boolean isWaiting(Player player) {
        return player != null && pendingByPlayer.containsKey(player.getUuid());
    }

    public boolean isWaiting(UUID playerId) {
        return playerId != null && pendingByPlayer.containsKey(playerId);
    }

    public String status(Player player) {
        PendingHold pending = player == null ? null : pendingByPlayer.get(player.getUuid());
        if (pending == null) {
            return "not waiting";
        }
        long elapsed = Math.max(0L, System.currentTimeMillis() - pending.startedAtMillis);
        return "waiting for " + pending.owner.shardId() + " (" + healthMonitor.stateName(pending.owner.shardId())
                + ") at protected " + formatPos(pending.protectedPosition) + " for " + elapsed
                + "ms reason=" + pending.holdReason;
    }

    /** Snapshot of the actual safe hold state, without changing its lifecycle. */
    public PlayerMeshStatus.Status titleStatus(Player player) {
        PendingHold pending = player == null ? null : pendingByPlayer.get(player.getUuid());
        if (pending == null) return null;
        if (healthMonitor.isOnline(pending.owner.shardId())) {
            return new PlayerMeshStatus.Status("Restoring world", "Loading protected position and chunks", pending.owner.shardId(), true);
        }
        String title = pending.kind == HoldKind.INITIAL_JOIN ? "Waiting for server" : "Reconnecting";
        return new PlayerMeshStatus.Status(title, pending.owner.shardId() + " is " + healthMonitor.stateName(pending.owner.shardId()), pending.owner.shardId(), true);
    }

    /** Keeps coordinates pinned while allowing camera yaw/pitch changes. */
    public boolean handleMove(PlayerMoveEvent event) {
        if (event == null) {
            return false;
        }
        PendingHold pending = pendingByPlayer.get(event.getPlayer().getUuid());
        if (pending == null) {
            return false;
        }
        Pos requested = event.getNewPosition();
        Pos hold = pending.clientHoldPosition;
        event.setNewPosition(new Pos(hold.x(), hold.y(), hold.z(), requested.yaw(), requested.pitch()));
        sendStatus(pending, false);
        return true;
    }

    /**
     * Blocks only gameplay mutations during a hold.
     *
     * <p>Protocol/control packets must pass through to Minestom. In particular, cancelling chunk
     * batch acknowledgement, teleport confirmation, or player-loaded packets leaves the vanilla
     * client on the Loading Terrain screen even though PlayerSpawnEvent has already fired.</p>
     */
    public boolean handlePacket(PlayerPacketEvent event) {
        if (event == null) {
            return false;
        }
        PendingHold pending = pendingByPlayer.get(event.getPlayer().getUuid());
        if (pending == null) {
            return false;
        }

        String packetName = event.getPacket().getClass().getSimpleName();
        PlayerHoldPacketPolicy.Decision decision = PlayerHoldPacketPolicy.classify(packetName);
        if (decision == PlayerHoldPacketPolicy.Decision.PASS_PROTOCOL) {
            logHoldProtocolPacket(pending, packetName);
            return false;
        }
        if (decision != PlayerHoldPacketPolicy.Decision.BLOCK_GAMEPLAY) {
            return false;
        }

        event.setCancelled(true);
        if (!config.playerStatusTitlesEnabled) event.getPlayer().sendActionBar(Component.text(status(event.getPlayer())));
        return true;
    }

    /**
     * Held players are moved out of the real mesh instance, so unavailable shard chunks should be
     * cleared normally instead of leaving stale world data around the player.
     */
    public boolean isProtectedChunk(String shardId, String dimension, int chunkX, int chunkZ) {
        return false;
    }

    public void playerLeft(Player player) {
        if (player == null) {
            return;
        }
        PendingHold removed = pendingByPlayer.remove(player.getUuid());
        initialPreflightByPlayer.remove(player.getUuid());
        loginTraceByPlayer.remove(player.getUuid());
        if (removed != null) {
            System.out.printf("[gateway] authority hold removed for disconnected player %s without overwriting protected position %s reason=%s%n",
                    player.getUsername(), formatPos(removed.protectedPosition), removed.holdReason);
        }
    }

    @Override
    public void shardBecameUnavailable(ShardRoute shard, String stateName) {
        if (shard == null || !config.freezePlayersWhenAuthorityShardUnavailable) {
            return;
        }
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            String authorityShardId = authorityRouter.authorityShardId(player.getUuid());
            if (!shard.shardId().equals(authorityShardId) || isWaiting(player)) {
                continue;
            }
            Pos protectedPosition = player.getPosition();
            String dimension = playerDimensions.dimension(player);
            String gameMode = GatewayPlayerSnapshots.gameModeKey(player);
            PendingHold pending = new PendingHold(
                    player,
                    dimension,
                    protectedPosition,
                    holdingPosition(player, dimension, protectedPosition),
                    shard,
                    gameMode,
                    GatewayPlayerSnapshots.shouldAllowFlying(gameMode, player),
                    player.isFlying(),
                    System.currentTimeMillis(),
                    HoldKind.LIVE_AUTHORITY_LOSS,
                    "live-authority-" + stateName
            );
            registerHold(pending);
        }
    }

    @Override
    public void shardBecameOnline(ShardRoute shard, boolean initial) {
        if (shard != null) {
            scheduler.execute(() -> checkShard(shard.shardId()));
        }
    }

    private boolean registerHold(PendingHold pending) {
        PendingHold previous = pendingByPlayer.putIfAbsent(pending.player.getUuid(), pending);
        if (previous != null) {
            return true;
        }
        playerDimensions.setDimension(pending.player, pending.dimension);
        streamer.clear(pending.player.getUuid());
        applyHoldOnTick(pending);
        if (!config.playerStatusTitlesEnabled) pending.player.sendMessage(Component.text("ServerMesh is protecting your exact position while shard "
                + pending.owner.shardId() + " is unavailable. Reason: " + pending.holdReason));
        sendStatus(pending, true);
        long cachedAge = healthMonitor.cachedStatusAgeMillis(pending.owner.shardId());
        System.out.printf("[gateway] authority hold entered player=%s kind=%s dimension=%s position=%s owner=%s holdReason=%s cachedState=%s cachedStatusAge=%dms persisted=%s%n",
                pending.player.getUsername(), pending.kind, pending.dimension, formatPos(pending.protectedPosition),
                pending.owner.shardId(), pending.holdReason, healthMonitor.stateName(pending.owner.shardId()),
                cachedAge, persistenceStore.describe(pending.player.getUuid()));
        try {
            holdListener.accept(pending.player);
        } catch (Throwable t) {
            System.err.printf("[gateway] authority hold listener failed for %s: %s%n",
                    pending.player.getUsername(), t.getMessage());
        }
        return true;
    }

    private void applyHoldOnTick(PendingHold pending) {
        Player player = pending.player;
        InstanceContainer holdInstance = instances.holdInstance(pending.dimension);
        Runnable apply = () -> {
            if (pendingByPlayer.get(player.getUuid()) != pending || !player.isOnline()) {
                return;
            }
            applyHoldAbilities(player);
            CompletableFuture<Void> move = player.getInstance() == holdInstance
                    ? player.teleport(pending.clientHoldPosition)
                    : player.setInstance(holdInstance, pending.clientHoldPosition);
            move.whenComplete((ignored, error) -> {
                if (error != null) {
                    System.err.printf("[gateway] authority hold instance move failed for %s: %s%n",
                            player.getUsername(), rootMessage(error));
                }
            });
        };
        Instance current = player.getInstance();
        if (current == null) {
            apply.run();
        } else {
            current.scheduleNextTick(ignored -> apply.run());
        }
    }

    private ProbeResult probeConfigurationReadiness(ShardRoute owner) {
        boolean cachedOnline = healthMonitor.isOnline(owner.shardId());
        long cachedAge = healthMonitor.cachedStatusAgeMillis(owner.shardId());
        if (!cachedOnline) {
            return new ProbeResult(false, cachedAge, false, false, "cached-not-online");
        }
        boolean directHealth = healthMonitor.directProbe(owner, config.safeJoinConfigurationProbeTimeoutMillis);
        return new ProbeResult(true, cachedAge, directHealth, directHealth,
                directHealth ? "fast-health-ready" : "fast-health-failed");
    }

    private ProbeResult probeInitialReadiness(ShardRoute owner, String dimension, Pos position) {
        boolean cachedOnline = healthMonitor.isOnline(owner.shardId());
        long cachedAge = healthMonitor.cachedStatusAgeMillis(owner.shardId());
        if (!cachedOnline) {
            return new ProbeResult(false, cachedAge, false, false, "cached-not-online");
        }
        boolean directHealth = healthMonitor.directProbe(owner);
        if (!directHealth) {
            return new ProbeResult(true, cachedAge, false, false, "direct-health-failed");
        }
        try {
            ChunkSnapshot snapshot = shardClient.chunkSnapshot(owner, position.chunkX(), position.chunkZ());
            boolean snapshotReady = snapshot != null && MeshDimension.normalize(snapshot.dimension()).equals(MeshDimension.normalize(dimension));
            return new ProbeResult(true, cachedAge, true, snapshotReady,
                    snapshotReady ? "ready" : "center-snapshot-invalid");
        } catch (Exception e) {
            return new ProbeResult(true, cachedAge, true, false, "center-snapshot-failed:" + rootMessage(e));
        }
    }

    private void safeCheckAll() {
        try {
            for (PendingHold pending : pendingByPlayer.values()) {
                checkOne(pending);
            }
        } catch (Throwable t) {
            System.err.println("[gateway] authority hold check failed: " + t.getMessage());
        }
    }

    private void checkShard(String shardId) {
        for (PendingHold pending : pendingByPlayer.values()) {
            if (pending.owner.shardId().equals(shardId)) {
                checkOne(pending);
            }
        }
    }

    private void checkOne(PendingHold pending) {
        Player player = pending.player;
        if (!player.isOnline()) {
            pendingByPlayer.remove(player.getUuid(), pending);
            return;
        }

        if (!healthMonitor.isOnline(pending.owner.shardId())) {
            sendStatus(pending, false);
            return;
        }
        if (!pending.releaseInProgress.compareAndSet(false, true)) {
            return;
        }

        prepareCollisionChunks(pending).whenComplete((preparedRelease, error) -> {
            if (error != null) {
                pending.releaseInProgress.set(false);
                long now = System.currentTimeMillis();
                if (now - pending.lastFailureLogMillis >= 2000L) {
                    pending.lastFailureLogMillis = now;
                    System.err.printf("[gateway] authority hold readiness failed player=%s owner=%s position=%s holdReason=%s cachedStatusAge=%dms probeResult=%s%n",
                            player.getUsername(), pending.owner.shardId(), formatPos(pending.protectedPosition), pending.holdReason,
                            healthMonitor.cachedStatusAgeMillis(pending.owner.shardId()), rootMessage(error));
                }
                sendStatus(pending, false);
                return;
            }
            logProbe("release", player, pending.owner, pending.protectedPosition, pending.holdReason, preparedRelease.probe());
            releaseOnTick(pending, "direct-health-and-collision-chunks-ready", preparedRelease.chunks());
        });
    }

    private CompletableFuture<PreparedRelease> prepareCollisionChunks(PendingHold pending) {
        long timeout = Math.max(500L, config.safeJoinChunkReadyTimeoutMillis);
        String dimension = pending.dimension;
        Pos position = pending.protectedPosition;
        int radius = collisionRadius();
        InstanceContainer instance = instances.instance(dimension);

        return CompletableFuture.supplyAsync(() -> {
            ShardRoute currentBestOwner = directory.ownerForBlock(dimension, position.x(), position.z());
            if (!currentBestOwner.shardId().equals(pending.owner.shardId())) {
                throw new IllegalStateException("protected-owner-changed:expected=" + pending.owner.shardId()
                        + ",actual=" + currentBestOwner.shardId());
            }
            Map<String, ShardRoute> routes = new LinkedHashMap<>();
            List<ChunkTarget> targets = new ArrayList<>();
            for (int cx = position.chunkX() - radius; cx <= position.chunkX() + radius; cx++) {
                for (int cz = position.chunkZ() - radius; cz <= position.chunkZ() + radius; cz++) {
                    ShardRoute route = directory.ownerForChunk(dimension, cx, cz);
                    routes.putIfAbsent(route.shardId(), route);
                    targets.add(new ChunkTarget(route, cx, cz));
                }
            }

            for (ShardRoute route : routes.values()) {
                if (!healthMonitor.isOnline(route.shardId())) {
                    throw new IllegalStateException("cached-not-online:" + route.shardId() + ":" + healthMonitor.stateName(route.shardId()));
                }
                if (!healthMonitor.directProbe(route)) {
                    throw new IllegalStateException("direct-health-failed:" + route.shardId());
                }
            }

            List<PreparedChunk> prepared = new ArrayList<>(targets.size());
            for (ChunkTarget target : targets) {
                final ChunkSnapshot snapshot;
                try {
                    snapshot = shardClient.chunkSnapshot(target.owner, target.chunkX, target.chunkZ);
                } catch (Exception e) {
                    throw new IllegalStateException("chunkSnapshot-failed:" + target.owner.shardId()
                            + ":" + target.chunkX + "," + target.chunkZ + ":" + rootMessage(e), e);
                }
                if (snapshot == null) {
                    throw new IllegalStateException("chunkSnapshot-null:" + target.owner.shardId() + ":" + target.chunkX + "," + target.chunkZ);
                }
                prepared.add(new PreparedChunk(target.owner, target.chunkX, target.chunkZ, snapshot));
            }
            return prepared;
        }, chunkWorker).thenCompose(prepared -> {
            List<CompletableFuture<Void>> rewrites = new ArrayList<>(prepared.size());
            for (PreparedChunk chunk : prepared) {
                rewrites.add(loadChunkOnTick(instance, chunk.chunkX, chunk.chunkZ)
                        .thenCompose(loaded -> rewriteChunkOnTick(instance, loaded, chunk.snapshot, chunk.owner)));
            }
            return CompletableFuture.allOf(rewrites.toArray(CompletableFuture[]::new))
                    .thenApply(ignored -> new PreparedRelease(
                            new ProbeResult(
                                    true,
                                    healthMonitor.cachedStatusAgeMillis(pending.owner.shardId()),
                                    true,
                                    true,
                                    "collision-chunks-ready:" + prepared.size()
                            ),
                            List.copyOf(prepared)
                    ));
        }).orTimeout(timeout, TimeUnit.MILLISECONDS);
    }

    private CompletableFuture<Chunk> loadChunkOnTick(InstanceContainer instance, int chunkX, int chunkZ) {
        CompletableFuture<Chunk> result = new CompletableFuture<>();
        instance.scheduleNextTick(inst -> inst.loadChunk(chunkX, chunkZ).whenComplete((chunk, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
            } else if (chunk == null) {
                result.completeExceptionally(new IllegalStateException("loadChunk returned null"));
            } else {
                result.complete(chunk);
            }
        }));
        return result;
    }

    private CompletableFuture<Void> rewriteChunkOnTick(InstanceContainer instance,
                                                         Chunk chunk,
                                                         ChunkSnapshot snapshot,
                                                         ShardRoute owner) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        instance.scheduleNextTick(inst -> {
            try {
                if (!healthMonitor.isOnline(owner.shardId())) {
                    throw new IllegalStateException("owner became " + healthMonitor.stateName(owner.shardId()));
                }
                ChunkSnapshotApplier.rewriteChunkFromSnapshot(chunk, snapshot);
                result.complete(null);
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result;
    }

    private void releaseOnTick(PendingHold pending, String releaseReason, List<PreparedChunk> preparedChunks) {
        InstanceContainer instance = instances.instance(pending.dimension);
        instance.scheduleNextTick(inst -> {
            if (pendingByPlayer.get(pending.player.getUuid()) != pending || !pending.player.isOnline()) {
                return;
            }
            if (!allPreparedOwnersOnline(pending, preparedChunks)) {
                pending.releaseInProgress.set(false);
                return;
            }

            CompletableFuture<Void> move;
            if (pending.player.getInstance() != instance) {
                move = pending.player.setInstance(instance, pending.protectedPosition);
            } else {
                move = pending.player.teleport(pending.protectedPosition);
            }
            move.whenComplete((ignored, error) -> instance.scheduleNextTick(tick -> {
                if (error != null) {
                    pending.releaseInProgress.set(false);
                    System.err.printf("[gateway] authority hold final teleport failed for %s: %s%n",
                            pending.player.getUsername(), rootMessage(error));
                    applyHoldOnTick(pending);
                    return;
                }
                try {
                    sendPreparedChunks(pending, instance, preparedChunks);
                    finalizeRelease(pending, releaseReason);
                } catch (Throwable sendError) {
                    pending.releaseInProgress.set(false);
                    System.err.printf("[gateway] authority hold release chunk refresh failed for %s: %s%n",
                            pending.player.getUsername(), rootMessage(sendError));
                    applyHoldOnTick(pending);
                }
            }));
        });
    }

    private boolean allPreparedOwnersOnline(PendingHold pending, List<PreparedChunk> preparedChunks) {
        if (!healthMonitor.isOnline(pending.owner.shardId())) {
            return false;
        }
        for (PreparedChunk prepared : preparedChunks) {
            if (!healthMonitor.isOnline(prepared.owner.shardId())) {
                return false;
            }
        }
        return true;
    }

    private void sendPreparedChunks(PendingHold pending,
                                    InstanceContainer instance,
                                    List<PreparedChunk> preparedChunks) {
        Player player = pending.player;
        if (!player.isOnline() || player.getInstance() != instance) {
            throw new IllegalStateException("player-not-in-restored-instance");
        }
        player.sendPacket(new ChunkBatchStartPacket());
        int sent = 0;
        for (PreparedChunk prepared : preparedChunks) {
            Chunk chunk = instance.getChunk(prepared.chunkX, prepared.chunkZ);
            if (chunk == null) {
                throw new IllegalStateException("prepared-chunk-not-loaded:" + prepared.chunkX + "," + prepared.chunkZ);
            }
            player.sendPacket(chunk.getFullDataPacket());
            sent++;
        }
        player.sendPacket(new ChunkBatchFinishedPacket(sent));
        System.out.printf("[gateway] authority hold restored collision chunks player=%s owner=%s position=%s sent=%d%n",
                player.getUsername(), pending.owner.shardId(), formatPos(pending.protectedPosition), sent);
    }

    private void finalizeRelease(PendingHold pending, String releaseReason) {
        Player player = pending.player;
        if (!pendingByPlayer.remove(player.getUuid(), pending)) {
            return;
        }
        if (!player.isOnline()) {
            return;
        }

        playerDimensions.setDimension(player, pending.dimension);
        player.setAutoViewable(true);
        player.setNoGravity(false);
        player.setInvulnerable("creative".equals(pending.gameMode) || "spectator".equals(pending.gameMode));
        GatewayPlayerSnapshots.applyGameMode(player, pending.gameMode, pending.allowFlying, pending.flying);
        streamer.clear(player.getUuid());
        streamer.update(player.getUuid(), pending.dimension, pending.protectedPosition, "safe-join-release");
        authorityRouter.playerJoined(player, pending.protectedPosition);
        portalProjectionManager.recordLivePlayerPose(player, pending.protectedPosition);
        visibilityManager.playerJoined(player);
        String persistenceReason = pending.kind == HoldKind.INITIAL_JOIN
                ? "safe-join-restored"
                : "live-authority-restored";
        persistenceStore.saveNowAt(player, pending.protectedPosition, authorityRouter.authorityShardId(player.getUuid()),
                pending.dimension, persistenceReason);
        if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh authority hold released on " + pending.owner.shardId()
                + " at " + formatPos(pending.protectedPosition) + "."));
        if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text("Mesh shard ready: " + pending.owner.shardId()));
        System.out.printf("[gateway] authority hold released player=%s kind=%s owner=%s position=%s holdReason=%s releaseReason=%s exactPositionPreserved=true%n",
                player.getUsername(), pending.kind, pending.owner.shardId(), formatPos(pending.protectedPosition),
                pending.holdReason, releaseReason);
        try {
            releaseListener.accept(player);
        } catch (Throwable t) {
            System.err.printf("[gateway] authority hold release listener failed for %s: %s%n",
                    player.getUsername(), t.getMessage());
        }
    }

    private void applyHoldAbilities(Player player) {
        player.setAutoViewable(false);
        player.setNoGravity(true);
        player.setInvulnerable(true);
        try {
            player.setFlying(false);
        } catch (Throwable ignored) {
        }
    }

    private void sendStatus(PendingHold pending, boolean force) {
        long now = System.currentTimeMillis();
        long interval = Math.max(250L, config.safeJoinStatusIntervalMillis);
        if (!force && now - pending.lastStatusMillis < interval) {
            return;
        }
        pending.lastStatusMillis = now;
        if (!config.playerStatusTitlesEnabled && pending.player.isOnline()) {
            pending.player.sendActionBar(Component.text("Waiting safely for shard " + pending.owner.shardId()
                    + " (" + healthMonitor.stateName(pending.owner.shardId()) + ") | exact position protected"));
        }
    }

    private void logProbe(String phase,
                          Player player,
                          ShardRoute owner,
                          Pos position,
                          String holdReason,
                          ProbeResult probe) {
        System.out.printf("[gateway] authority readiness phase=%s player=%s dimension=%s position=%s owner=%s holdReason=%s cachedOnline=%s cachedStatusAge=%dms directProbe=%s collisionProbe=%s probeResult=%s%n",
                phase,
                player == null ? "unknown" : player.getUsername(),
                owner.dimension(),
                formatPos(position),
                owner.shardId(),
                holdReason,
                probe.cachedOnline,
                probe.cachedAgeMillis,
                probe.directHealth,
                probe.chunkReady,
                probe.detail);
    }

    private void logHoldProtocolPacket(PendingHold pending, String packetName) {
        AtomicBoolean once = switch (packetName) {
            case "ClientChunkBatchReceivedPacket" -> pending.chunkBatchReceivedLogged;
            case "ClientTeleportConfirmPacket" -> pending.teleportConfirmedLogged;
            case "ClientPlayerLoadedPacket" -> pending.playerLoadedLogged;
            case "ClientConfigurationAckPacket" -> pending.configurationAcknowledgedLogged;
            default -> null;
        };
        if (once == null || !once.compareAndSet(false, true)) {
            return;
        }
        System.out.printf("[gateway] hold-protocol player=%s packet=%s elapsed=%dms instance=%s owner=%s protectedPosition=%s%n",
                pending.player.getUsername(),
                PlayerHoldPacketPolicy.protocolLabel(packetName),
                Math.max(0L, System.currentTimeMillis() - pending.startedAtMillis),
                describeInstance(pending.player),
                pending.owner.shardId(),
                formatPos(pending.protectedPosition));
    }

    private void logLoginStage(Player player, LoginTrace trace, String stage, String detail) {
        System.out.printf("[gateway] login-stage player=%s stage=%s timestamp=%d elapsed=%dms dimension=%s desiredPosition=%s %s%n",
                player == null ? "unknown" : player.getUsername(),
                stage,
                System.currentTimeMillis(),
                elapsedMillis(trace),
                trace.dimension,
                formatPos(trace.desiredPosition),
                detail == null ? "" : detail);
    }

    private long elapsedMillis(LoginTrace trace) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - trace.startedAtNanos));
    }

    private String describeInstance(Player player) {
        Instance instance = player.getInstance();
        if (instance == null) {
            return "none";
        }
        for (String dimension : instances.dimensions()) {
            if (instance == instances.holdInstance(dimension)) {
                return "authority-hold:" + dimension;
            }
            if (instance == instances.instance(dimension)) {
                return "mesh:" + dimension;
            }
        }
        return instance.getUuid().toString();
    }

    private int collisionRadius() {
        return Math.max(0, config.authorityUnavailableHoldCollisionRadiusChunks);
    }

    private static boolean withinChunkRadius(Pos position, int chunkX, int chunkZ, int radius) {
        return Math.abs(position.chunkX() - chunkX) <= radius && Math.abs(position.chunkZ() - chunkZ) <= radius;
    }

    private static String formatPos(Pos pos) {
        return String.format("%.2f %.2f %.2f", pos.x(), pos.y(), pos.z());
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    @Override
    public void close() {
        pendingByPlayer.clear();
        initialPreflightByPlayer.clear();
        loginTraceByPlayer.clear();
        scheduler.shutdownNow();
        chunkWorker.shutdownNow();
    }

    private record LoginTrace(long startedAtMillis,
                              long startedAtNanos,
                              String dimension,
                              Pos desiredPosition) {
    }

    private record InitialPreflight(String dimension,
                                    Pos protectedPosition,
                                    Pos clientHoldPosition,
                                    ShardRoute owner,
                                    ProbeResult probe) {
        private boolean matches(String candidateDimension, Pos candidatePosition) {
            return MeshDimension.normalize(dimension).equals(MeshDimension.normalize(candidateDimension))
                    && protectedPosition != null
                    && candidatePosition != null
                    && squaredDistance(protectedPosition, candidatePosition) < 0.000001D;
        }
    }

    private static double squaredDistance(Pos first, Pos second) {
        double dx = first.x() - second.x();
        double dy = first.y() - second.y();
        double dz = first.z() - second.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private enum HoldKind {
        INITIAL_JOIN,
        LIVE_AUTHORITY_LOSS
    }

    private record ProbeResult(boolean cachedOnline,
                               long cachedAgeMillis,
                               boolean directHealth,
                               boolean chunkReady,
                               String detail) {
        private boolean ready() {
            return cachedOnline && directHealth && chunkReady;
        }

        private String summary() {
            return "cached=" + cachedOnline + ",direct=" + directHealth + ",chunk=" + chunkReady + ",detail=" + detail;
        }
    }

    private record ChunkTarget(ShardRoute owner, int chunkX, int chunkZ) { }

    private record PreparedChunk(ShardRoute owner, int chunkX, int chunkZ, ChunkSnapshot snapshot) { }

    private record PreparedRelease(ProbeResult probe, List<PreparedChunk> chunks) { }

    private static final class PendingHold {
        private final Player player;
        private final String dimension;
        private final Pos protectedPosition;
        private final Pos clientHoldPosition;
        private final ShardRoute owner;
        private final String gameMode;
        private final boolean allowFlying;
        private final boolean flying;
        private final long startedAtMillis;
        private final HoldKind kind;
        private final String holdReason;
        private final AtomicBoolean releaseInProgress = new AtomicBoolean(false);
        private final AtomicBoolean chunkBatchReceivedLogged = new AtomicBoolean(false);
        private final AtomicBoolean teleportConfirmedLogged = new AtomicBoolean(false);
        private final AtomicBoolean playerLoadedLogged = new AtomicBoolean(false);
        private final AtomicBoolean configurationAcknowledgedLogged = new AtomicBoolean(false);
        private volatile long lastStatusMillis;
        private volatile long lastFailureLogMillis;

        private PendingHold(Player player,
                            String dimension,
                            Pos protectedPosition,
                            Pos clientHoldPosition,
                            ShardRoute owner,
                            String gameMode,
                            boolean allowFlying,
                            boolean flying,
                            long startedAtMillis,
                            HoldKind kind,
                            String holdReason) {
            this.player = player;
            this.dimension = MeshDimension.normalize(dimension);
            this.protectedPosition = protectedPosition;
            this.clientHoldPosition = clientHoldPosition;
            this.owner = owner;
            this.gameMode = gameMode;
            this.allowFlying = allowFlying;
            this.flying = flying;
            this.startedAtMillis = startedAtMillis;
            this.kind = kind;
            this.holdReason = holdReason;
        }
    }

}

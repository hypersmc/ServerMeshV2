package com.servermesh.gateway.server;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.ServerMeshBuild;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.backend.BackendPlayerSessionManager;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.block.PaperLiveBlockBridge;
import com.servermesh.gateway.chunk.InterestWindowStreamer;
import com.servermesh.gateway.chunk.ChunkStreamDiagnostics;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.config.GatewayConfigMigration;
import com.servermesh.gateway.config.GatewayConfigLayout;
import com.servermesh.gateway.security.GatewayMeshSecurity;
import com.servermesh.common.security.MeshTls;
import com.servermesh.gateway.security.GatewayPlayerAuthentication;
import com.servermesh.gateway.entity.EntityStreamManager;
import com.servermesh.gateway.entity.PortalEntityProjectionManager;
import com.servermesh.gateway.interaction.BlockInteractionRouter;
import com.servermesh.gateway.interaction.PlayerCombatRouter;
import com.servermesh.gateway.interaction.PlayerCommandRouter;
import com.servermesh.gateway.interaction.PlayerFoodRouter;
import com.servermesh.gateway.lifecycle.OfflineGuardrails;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.lifecycle.WorldProfileGuard;
import com.servermesh.gateway.provision.GatewayBootstrapProfiles;
import com.servermesh.gateway.node.PersistentNodeRegistry;
import com.servermesh.gateway.node.PersistentTransportServer;
import com.servermesh.gateway.node.NativeChunkDataServer;
import com.servermesh.gateway.node.TcpOnlyMeshNodeClient;
import com.servermesh.gateway.player.GatewayPlayerSnapshots;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.player.PlayerFallDamageRouter;
import com.servermesh.gateway.player.PlayerPersistenceStore;
import com.servermesh.gateway.player.PlayerRespawnResolver;
import com.servermesh.gateway.player.PlayerSafeJoinManager;
import com.servermesh.gateway.player.PlayerMeshStatus;
import com.servermesh.gateway.player.PlayerStateSyncManager;
import com.servermesh.gateway.player.PlayerVisibilityManager;
import com.servermesh.gateway.portal.PortalPreviewManager;
import com.servermesh.gateway.portal.PortalTransferManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.test.CoreGameplayTestManager;
import com.servermesh.gateway.test.ServerMeshGatewayCommand;
import com.servermesh.gateway.test.ShardBorderDebug;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryClickEvent;
import net.minestom.server.event.inventory.InventoryCloseEvent;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.PlayerFinishItemUseEvent;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerDeathEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerRespawnEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.InstanceManager;
import net.minestom.server.listener.manager.PacketListenerManager;
import net.minestom.server.network.ConnectionState;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.nio.file.Path;

public final class MeshGatewayServer {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static void main(String[] args) throws Exception {
        // Minestom normally registers its own SIGTERM hook at start(). Avoid
        // racing that hook with ours: ServerMesh must save players before
        // stopping Minestom, then close backend sessions and private listeners.
        System.setProperty("minestom.shutdown-on-signal", "false");
        GatewayConfig config = loadConfig();
        if (config.shards.isEmpty()) {
            System.out.println("[gateway] no shards configured. Edit gateway.json and restart. "
                    + "Automatic mTLS CA and enrollment credentials will be created on the next start.");
            return;
        }
        // Validate public authentication policy before binding any mesh listeners.
        String playerAuthMode = GatewayPlayerAuthentication.validate(config);
        PlayerPersistenceStore playerPersistenceStore = new PlayerPersistenceStore(config);
        PlayerDimensionManager playerDimensionManager = new PlayerDimensionManager(config);
        RegionDirectory directory = new RegionDirectory(config.shards);

        if (!"tcp-only".equalsIgnoreCase(config.nodeTransport)
                || !config.chunkSnapshotBinaryTransportEnabled
                || !config.persistentTransportEnabled
                || !config.persistentTransportRequestReplyEnabled) {
            throw new IllegalArgumentException("0.2.6.13 requires nodeTransport=tcp-only, "
                    + "chunkSnapshotBinaryTransportEnabled=true, persistentTransportEnabled=true "
                    + "and persistentTransportRequestReplyEnabled=true. HTTP is not supported.");
        }
        // In ordinary hosted containers, create the private CA + tokens under
        // the Gateway's own persistent working directory. Advanced installations
        // may still supply SERVERMESH_TLS_* environment variables explicitly.
        GatewayMeshSecurity autoSecurity = null;
        if (config.autoMeshCertificates && !MeshTls.manualEnvironmentPresent()) {
            Path configDirectory = Path.of(System.getProperty("config", "gateway.json"))
                    .toAbsolutePath().normalize().getParent();
            autoSecurity = new GatewayMeshSecurity(configDirectory, config.shards);
            MeshTls.installAuto(autoSecurity.context(), true);
        } else {
            MeshTls.context();
        }
        if (config.worldProfile != null && config.worldProfile.enabled && !config.persistentTransportEnabled) {
            throw new IllegalArgumentException("worldProfile enforcement requires persistentTransportEnabled=true");
        }
        GatewayBootstrapProfiles bootstrapProfiles = null;
        if (config.worldProfile != null && config.worldProfile.bootstrap != null
                && config.worldProfile.bootstrap.enabled) {
            // Validate all shard-scoped keys and profiles before binding the
            // network listener. Profile admission can stay disabled while new
            // shards are staged from the same central profile.
            bootstrapProfiles = new GatewayBootstrapProfiles(config, MAPPER,
                    autoSecurity == null ? shard -> null : autoSecurity::tokenFor);
            System.out.printf("[gateway] bootstrap world profile service configured for %d shards on private mesh transport%n",
                    bootstrapProfiles.allowedShards());
        }
        PersistentNodeRegistry persistentRegistry = new PersistentNodeRegistry();
        // Validate the complete profile before binding any listeners or admitting shards.
        new WorldProfileGuard(config.worldProfile, persistentRegistry,
                MinecraftServer.VERSION_NAME, directory.shards(),
                config.persistentTransportHeartbeatTimeoutMillis);
        if (config.worldProfile.enabled) {
            System.out.printf("[gateway] worldProfile enforcement enabled id=%s revision=%s Minecraft=%s dimensions=%d%n",
                    config.worldProfile.profileId, config.worldProfile.revision,
                    config.worldProfile.minecraftVersion, config.worldProfile.dimensions.size());
        }
        PersistentTransportServer persistentTransport = null;
        NativeChunkDataServer nativeChunkData = null;
        if (config.persistentTransportEnabled) {
            persistentTransport = new PersistentTransportServer(MAPPER, persistentRegistry, config.persistentTransportHost, config.persistentTransportPort);
            if (autoSecurity != null) persistentTransport.setAutoSecurity(autoSecurity);
            if (bootstrapProfiles != null) persistentTransport.setBootstrapProfiles(bootstrapProfiles);
            if (config.chunkSnapshotBinaryTransportEnabled) {
                nativeChunkData = new NativeChunkDataServer(
                        config.nativeChunkTransportSharedSecret,
                        java.util.Set.copyOf(config.shards.stream().map(route -> route.shardId()).toList()),
                        MAPPER, config.chunkStreamDiagnosticsEnabled, autoSecurity);
                if (autoSecurity != null
                        && (config.nativeChunkTransportSharedSecret == null
                            || config.nativeChunkTransportSharedSecret.isBlank())) {
                    System.out.println("[gateway] native chunk HMAC using individual auto-enrollment keys per shard");
                }
                persistentTransport.setNativeChunkDataServer(nativeChunkData);
            }
            persistentTransport.start();
        }

        MeshNodeClient shardClient = new TcpOnlyMeshNodeClient(
                persistentTransport, nativeChunkData, persistentRegistry, config);
        System.out.printf("[gateway] STRICT mTLS-only mesh transport on %s:%d; "
                        + "native chunk TCP + JSONL request/reply; HTTP fallback REMOVED%n",
                config.persistentTransportHost, config.persistentTransportPort);

        String buildVersion = ServerMeshBuild.version();
        System.out.println("[gateway] ServerMeshV2 build version=" + buildVersion);
        MinecraftServer server = MinecraftServer.init();
        ChunkStreamDiagnostics chunkDiagnostics = new ChunkStreamDiagnostics(config);
        // Minestom verifies the Mojang session during LOGIN, before any
        // AsyncPlayerConfigurationEvent, PlayerSpawnEvent, or persisted state access.
        GatewayPlayerAuthentication.enable(playerAuthMode);
        MinecraftServer.setBrandName("ServerMesh Gateway " + buildVersion);

        InstanceManager instanceManager = MinecraftServer.getInstanceManager();
        GatewayDimensionInstances meshInstances = GatewayDimensionInstances.create(config, instanceManager, directory);
        InstanceContainer meshInstance = meshInstances.defaultInstance();

        BlockEntityStore blockEntityStore = new BlockEntityStore();
        ShardHealthMonitor healthMonitor = new ShardHealthMonitor(config, directory, shardClient, persistentRegistry, meshInstances, playerDimensionManager, blockEntityStore);
        meshInstances.installGenerators(directory, shardClient, healthMonitor, blockEntityStore, chunkDiagnostics);

        InterestWindowStreamer streamer = new InterestWindowStreamer(config, directory, shardClient, healthMonitor, meshInstances, chunkDiagnostics);
        AuthorityRouter authorityRouter = new AuthorityRouter(config, directory, shardClient, healthMonitor, playerDimensionManager);
        BackendPlayerSessionManager backendPlayerSessions = new BackendPlayerSessionManager(
                config, directory, shardClient, healthMonitor, authorityRouter, playerDimensionManager);
        backendPlayerSessions.setChunkStreamDiagnostics(chunkDiagnostics);
        BlockInteractionRouter blockInteractionRouter = new BlockInteractionRouter(config, directory, shardClient, healthMonitor, meshInstances, blockEntityStore, playerDimensionManager);
        blockInteractionRouter.setPaperInventoryShardResolver(backendPlayerSessions::paperInventoryAuthorityShard);
        blockInteractionRouter.setNativeContainerOpener(backendPlayerSessions::openNativeContainer);
        blockInteractionRouter.setNativeBlockUseSender(backendPlayerSessions::sendNativeBlockUse);
        EntityStreamManager entityStreamManager = new EntityStreamManager(
                config, directory, shardClient, healthMonitor, meshInstances, playerDimensionManager,
                backendPlayerSessions::hasPaperInventoryAuthority);
        PlayerVisibilityManager playerVisibilityManager = new PlayerVisibilityManager(config, directory, shardClient, healthMonitor, meshInstance, playerDimensionManager);
        PlayerStateSyncManager playerStateSyncManager = new PlayerStateSyncManager(
                config, directory, shardClient, healthMonitor, authorityRouter, backendPlayerSessions);
        PlayerCombatRouter playerCombatRouter = new PlayerCombatRouter(config, directory, shardClient, healthMonitor, authorityRouter, playerStateSyncManager);
        PlayerCommandRouter playerCommandRouter = new PlayerCommandRouter(
                directory, shardClient, healthMonitor, authorityRouter, playerDimensionManager, backendPlayerSessions);
        PlayerFoodRouter playerFoodRouter = new PlayerFoodRouter(directory, shardClient, healthMonitor, authorityRouter, playerStateSyncManager);
        PlayerFallDamageRouter playerFallDamageRouter = new PlayerFallDamageRouter(config, directory, shardClient, healthMonitor, authorityRouter, playerStateSyncManager, meshInstance);
        PlayerRespawnResolver playerRespawnResolver = new PlayerRespawnResolver(config, meshInstance, playerPersistenceStore, directory, healthMonitor);
        PortalPreviewManager portalPreviewManager = new PortalPreviewManager(config, directory, healthMonitor, shardClient, playerDimensionManager, meshInstances);
        PortalEntityProjectionManager portalEntityProjectionManager = new PortalEntityProjectionManager(config, shardClient, healthMonitor, meshInstances, playerDimensionManager, portalPreviewManager);
        PortalTransferManager portalTransferManager = new PortalTransferManager(config, directory, healthMonitor, shardClient, streamer, authorityRouter, playerDimensionManager, playerPersistenceStore, meshInstances, portalPreviewManager);
        PlayerSafeJoinManager safeJoinManager = new PlayerSafeJoinManager(
                config, directory, healthMonitor, shardClient, meshInstances, streamer, authorityRouter,
                playerDimensionManager, playerPersistenceStore, portalEntityProjectionManager, playerVisibilityManager);
        PlayerMeshStatus meshStatus = new PlayerMeshStatus(config, safeJoinManager, authorityRouter,
                backendPlayerSessions, healthMonitor, playerStateSyncManager);
        authorityRouter.setExternallyHeldPlayerPredicate(safeJoinManager::isWaiting);
        healthMonitor.setProtectedChunkPredicate(safeJoinManager::isProtectedChunk);
        CoreGameplayTestManager coreTestManager = new CoreGameplayTestManager(
                authorityRouter, playerDimensionManager, safeJoinManager, directory, playerPersistenceStore, config);
        safeJoinManager.setHoldListener(coreTestManager::onSafeJoinHold);
        safeJoinManager.setReleaseListener(player -> {
            coreTestManager.onJoin(player);
            backendPlayerSessions.playerReady(player);
        });
        blockInteractionRouter.setPortalPreviewManager(portalPreviewManager);
        blockInteractionRouter.setPlayerRespawnResolver(playerRespawnResolver);
        OfflineGuardrails offlineGuardrails = new OfflineGuardrails(authorityRouter, entityStreamManager, playerVisibilityManager);
        PaperLiveBlockBridge paperLiveBlockBridge = new PaperLiveBlockBridge(config, directory, healthMonitor, meshInstances, MAPPER, blockEntityStore);
        paperLiveBlockBridge.setShardClient(shardClient);
        blockInteractionRouter.setDoorInteractionBridge(paperLiveBlockBridge);
        if (persistentTransport != null) {
            persistentTransport.setPushHandler((shardId, operation, payload) -> {
                paperLiveBlockBridge.handlePush(shardId, operation, payload);
                entityStreamManager.handlePush(shardId, operation, payload, MAPPER);
            });
        }
        final MeshNodeClient shardClientRef = shardClient;
        final PersistentTransportServer persistentTransportRef = persistentTransport;
        healthMonitor.addListener(offlineGuardrails);
        healthMonitor.addListener(safeJoinManager);
        healthMonitor.addListener(backendPlayerSessions);
        healthMonitor.start();
        var worldEnvironment = new com.servermesh.gateway.world.MeshWorldEnvironment(config, directory, shardClient, healthMonitor, meshInstances);
        worldEnvironment.start();
        entityStreamManager.start();
        playerVisibilityManager.start();
        playerStateSyncManager.start();
        portalPreviewManager.start();
        portalEntityProjectionManager.start();
        safeJoinManager.start();
        meshStatus.start();
        ShardBorderDebug borderDebug = new ShardBorderDebug(config, directory, playerDimensionManager, authorityRouter);
        borderDebug.start();
        MinecraftServer.getCommandManager().register(new ServerMeshGatewayCommand(
                coreTestManager, authorityRouter, playerDimensionManager, safeJoinManager, healthMonitor, borderDebug));

        var events = MinecraftServer.getGlobalEventHandler();
        registerOptionalSpecialMenuPacketBridges();

        events.addListener(AsyncPlayerConfigurationEvent.class, event -> {
            Player player = event.getPlayer();
            String dimension = initialPlayerDimension(config, playerPersistenceStore, player, playerDimensionManager);
            playerDimensionManager.setDimension(player, dimension);
            Pos spawn = spawnForPlayer(config, playerPersistenceStore, player);
            chunkDiagnostics.observe(player, dimension, spawn, "configuration-target");
            boolean holdBeforeSpawn = safeJoinManager.shouldSpawnInHold(player, dimension, spawn);
            event.setSpawningInstance(holdBeforeSpawn
                    ? meshInstances.holdInstance(dimension)
                    : meshInstances.instance(dimension));
            // Do not apply the game mode here. Minestom is still in SERVER_CONFIGURATION
            // and Player#setGameMode / Player#setAllowFlying can emit PlayerAbilitiesPacket,
            // which is only legal once the connection reaches the play state.
            player.setRespawnPoint(holdBeforeSpawn ? safeJoinManager.holdingPosition(player, dimension, spawn) : spawn);
            safeJoinManager.configurationInstanceSelected(player, holdBeforeSpawn, dimension, spawn);
        });

        events.addListener(PlayerSpawnEvent.class, event -> {
            if (!event.isFirstSpawn()) return;
            Player player = event.getPlayer();
            meshStatus.track(player);
            safeJoinManager.firstSpawnObserved(player);
            String dimension = initialPlayerDimension(config, playerPersistenceStore, player, playerDimensionManager);
            playerDimensionManager.setDimension(player, dimension);
            Pos spawn = spawnForPlayer(config, playerPersistenceStore, player);
            chunkDiagnostics.observe(player, dimension, spawn, "first-spawn-selected");
            logInitialLocationSelection(config, playerPersistenceStore, player, dimension, spawn);
            InitialPlayerMode mode = initialPlayerMode(config, playerPersistenceStore, player);
            GatewayPlayerSnapshots.applyGameMode(player, mode.gameMode(), mode.allowFlying(), mode.flying());

            if (safeJoinManager.beginIfNeeded(player, dimension, spawn, mode.gameMode(), mode.allowFlying(), mode.flying())) {
                return;
            }

            completeInitialJoin(player, dimension, spawn, mode, meshInstances, streamer, authorityRouter,
                    portalEntityProjectionManager, playerVisibilityManager, playerPersistenceStore, playerDimensionManager);
            coreTestManager.onJoin(player);
            backendPlayerSessions.playerReady(player);
        });

        events.addListener(PlayerMoveEvent.class, event -> {
            Player player = event.getPlayer();
            Pos next = event.getNewPosition();
            if (safeJoinManager.handleMove(event)) {
                return;
            }
            if (backendPlayerSessions.shouldSuppressFrontendMovement(player, next)) {
                event.setCancelled(true);
                return;
            }
            if (playerStateSyncManager.isKnownDead(player)) {
                event.setCancelled(true);
                player.sendActionBar(Component.text(playerStateSyncManager.deadReason(player)));
                return;
            }
            if (authorityRouter.shouldFreezeMovement(player, next)) {
                event.setCancelled(true);
                if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text(authorityRouter.frozenReason(player)));
                return;
            }
            if (portalTransferManager.handleMove(player, next)) {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (player.isOnline()) {
                        portalEntityProjectionManager.recordLivePlayerPose(player, player.getPosition());
                        backendPlayerSessions.playerMoved(player, player.getPosition(), player.isOnGround());
                    }
                });
                return;
            }
            String dimension = playerDimensionManager.dimension(player);
            ShardRoute owner = directory.ownerForBlock(dimension, next.x(), next.z());
            if (config.blockMovementIntoOfflineShards && healthMonitor.isUnavailable(owner.shardId())) {
                event.setCancelled(true);
                if (config.playerStatusTitlesEnabled) meshStatus.blocked(player, owner.shardId(), healthMonitor.stateName(owner.shardId()));
                else player.sendActionBar(Component.text("Mesh shard unavailable: " + owner.shardId() + " (" + healthMonitor.stateName(owner.shardId()) + ") | movement blocked"));
                return;
            }
            portalEntityProjectionManager.recordLivePlayerPose(player, next);
            streamer.update(player.getUuid(), playerDimensionManager.dimension(player), next, "accepted-movement");
            authorityRouter.playerMoved(player, next, event.isOnGround());
            backendPlayerSessions.playerMoved(player, next, event.isOnGround());
            portalPreviewManager.update(player, next);
            playerFallDamageRouter.handleMove(player, next, event.isOnGround());
            playerPersistenceStore.saveEventuallyAt(player, next, authorityRouter.authorityShardId(player.getUuid()),
                    playerDimensionManager.dimension(player), "move-accepted");
            coreTestManager.onMove(player, next);
        });

        events.addListener(PlayerPacketEvent.class, event -> {
            if (safeJoinManager.handlePacket(event)) {
                return;
            }
            if (playerCommandRouter.handlePacket(event)) {
                return;
            }
            if (backendPlayerSessions.handleFrontendPacket(event.getPlayer(), event.getPacket())) {
                event.setCancelled(true);
                return;
            }
            portalEntityProjectionManager.handlePlayerPacket(event.getPlayer(), event.getPacket());
            if (playerStateSyncManager.isKnownDead(event.getPlayer())) {
                String reason = playerStateSyncManager.deadReason(event.getPlayer());
                if (blockInteractionRouter.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
                if (entityStreamManager.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
                if (playerCombatRouter.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
            }
            if (authorityRouter.isPlayerFrozen(event.getPlayer())) {
                String reason = authorityRouter.frozenReason(event.getPlayer());
                if (blockInteractionRouter.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
                if (entityStreamManager.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
                if (playerCombatRouter.denyPacketBecausePlayerFrozen(event, reason)) {
                    return;
                }
            }
            blockInteractionRouter.handlePacket(event);
            if (!event.isCancelled()) {
                playerCombatRouter.handlePacket(event);
            }
            if (!event.isCancelled()) {
                entityStreamManager.handlePacket(event);
            }
        });


        events.addListener(PlayerFinishItemUseEvent.class, playerFoodRouter::handleFinish);

        events.addListener(InventoryPreClickEvent.class, blockInteractionRouter::handleInventoryPreClick);
        events.addListener(InventoryClickEvent.class, blockInteractionRouter::handleInventoryClick);
        events.addListener(InventoryCloseEvent.class, blockInteractionRouter::handleInventoryClose);
        registerOptionalAnvilInputListener(events, blockInteractionRouter);

        events.addListener(PlayerDeathEvent.class, event -> {
            coreTestManager.onDeath(event.getPlayer());
            if (backendPlayerSessions.hasPaperLifecycleAuthority(event.getPlayer().getUuid())) {
                event.setDeathText(Component.text("You died"));
                // Paper's native death broadcast is already relayed through the
                // private backend connection; suppress the gateway duplicate.
                event.setChatMessage(null);
                return;
            }
            event.setDeathText(Component.text("ServerMesh death: authority shard accepted lethal damage"));
            event.setChatMessage(Component.text(event.getPlayer().getUsername() + " died through ServerMesh authority"));
        });

        events.addListener(PlayerRespawnEvent.class, event -> {
            if (backendPlayerSessions.hasPaperLifecycleAuthority(event.getPlayer().getUuid())) {
                Pos resolvedRespawn = playerRespawnResolver.resolveRespawnPosition(event.getPlayer());
                boolean meshTargetArmed = backendPlayerSessions.beginPaperRespawnTarget(event.getPlayer(), resolvedRespawn);
                // The gateway-resolved bed/configured spawn is authoritative for
                // both same-shard and cross-shard respawn once the Paper target
                // transaction has been armed. If it cannot be armed, keep the
                // public connection at its current position until Paper's native
                // fallback teleport is relayed.
                event.setRespawnPosition(meshTargetArmed ? resolvedRespawn : event.getPlayer().getPosition());
                playerStateSyncManager.paperLifecycleRespawned(event.getPlayer());
                coreTestManager.onRespawn(event.getPlayer());
                return;
            }
            Pos respawn = playerRespawnResolver.resolveRespawnPosition(event.getPlayer());
            event.setRespawnPosition(respawn);
            playerStateSyncManager.handleRespawn(event.getPlayer(), respawn);
            coreTestManager.onRespawn(event.getPlayer());
        });

        events.addListener(PlayerDisconnectEvent.class, event -> {
            if (!safeJoinManager.isWaiting(event.getPlayer())) {
                playerPersistenceStore.saveNowAt(event.getPlayer(), event.getPlayer().getPosition(),
                        authorityRouter.authorityShardId(event.getPlayer().getUuid()),
                        playerDimensionManager.dimension(event.getPlayer()), "disconnect-accepted");
            }
            meshStatus.untrack(event.getPlayer());
            borderDebug.untrack(event.getPlayer());
            coreTestManager.onDisconnect(event.getPlayer());
            blockInteractionRouter.playerLeft(event.getPlayer());
            backendPlayerSessions.playerLeft(event.getPlayer());
            authorityRouter.playerLeft(event.getPlayer());
            playerVisibilityManager.playerLeft(event.getPlayer());
            playerStateSyncManager.playerLeft(event.getPlayer());
            playerFoodRouter.playerLeft(event.getPlayer());
            playerFallDamageRouter.playerLeft(event.getPlayer());
            portalTransferManager.playerLeft(event.getPlayer());
            portalEntityProjectionManager.playerLeft(event.getPlayer());
            portalPreviewManager.clear(event.getPlayer());
            safeJoinManager.playerLeft(event.getPlayer());
            chunkDiagnostics.playerLeft(event.getPlayer().getUuid());
            playerDimensionManager.remove(event.getPlayer());
        });

        GatewayShutdownCoordinator shutdown = new GatewayShutdownCoordinator(() -> {
            System.out.println("[gateway] stopping ServerMesh Gateway cleanly");
            // Save accepted client positions before Minestom disconnects players;
            // keep the existing safe-join rule so a temporary hold position never
            // overwrites a player's actual saved position.
            shutdownStep("player location save", () -> {
                for (Player player : List.copyOf(MinecraftServer.getConnectionManager().getOnlinePlayers())) {
                    try {
                        if (!safeJoinManager.isWaiting(player)) {
                            playerPersistenceStore.saveNowAt(player, player.getPosition(),
                                    authorityRouter.authorityShardId(player.getUuid()),
                                    playerDimensionManager.dimension(player), "gateway-stop");
                        }
                    } catch (Exception e) {
                        System.err.printf("[gateway] shutdown save failed for %s: %s%n",
                                player.getUsername(), e.getMessage());
                    }
                }
            });

            // Kick clients and stop the Minestom tick/network process before closing
            // the ServerMesh services that disconnect handlers still depend on.
            shutdownStep("mesh status titles", meshStatus::close);
            shutdownStep("shard border debug", borderDebug::close);
            shutdownStep("world environment", worldEnvironment::close);
            shutdownStep("Minestom", MinecraftServer::stopCleanly);
            shutdownStep("chunk streamer", streamer::close);
            shutdownStep("chunk diagnostics", chunkDiagnostics::close);
            shutdownStep("shard health", healthMonitor::close);
            shutdownStep("block interactions", blockInteractionRouter::close);
            shutdownStep("entity streaming", entityStreamManager::close);
            shutdownStep("player visibility", playerVisibilityManager::close);
            shutdownStep("player state", playerStateSyncManager::close);
            shutdownStep("combat", playerCombatRouter::close);
            shutdownStep("backend Paper sessions", backendPlayerSessions::close);
            shutdownStep("command routing", playerCommandRouter::close);
            shutdownStep("food", playerFoodRouter::close);
            shutdownStep("fall damage", playerFallDamageRouter::close);
            shutdownStep("portal entity projection", portalEntityProjectionManager::close);
            shutdownStep("portal preview", portalPreviewManager::close);
            shutdownStep("safe join", safeJoinManager::close);
            shutdownStep("core tests", coreTestManager::close);
            shutdownStep("node client", shardClientRef::close);
            if (persistentTransportRef != null) {
                shutdownStep("persistent transport", persistentTransportRef::close);
            }
            System.out.println("[gateway] ServerMesh Gateway stopped");
        });
        Runtime.getRuntime().addShutdownHook(
                new Thread(shutdown::stop, "servermesh-gateway-shutdown"));

        System.out.printf("[gateway] starting ServerMesh Gateway version=%s on %s:%d%n",
                buildVersion, config.listenHost, config.listenPort);
        System.out.println("[gateway] client connects here only; shard changes happen behind this one session");
        server.start(config.listenHost, config.listenPort);
        GatewayConsoleInput.start(command -> MinecraftServer.getCommandManager().execute(
                        MinecraftServer.getCommandManager().getConsoleSender(), command),
                () -> {
                    shutdown.stop();
                    System.exit(0);
                });
        System.out.println("[gateway] console ready: stop | quit | exit; other commands routed to Minestom");
    }

    @FunctionalInterface
    private interface ShutdownTask {
        void run() throws Exception;
    }

    private static void shutdownStep(String name, ShutdownTask task) {
        try {
            task.run();
        } catch (Exception e) {
            System.err.printf("[gateway] shutdown %s failed: %s%n", name, e.getMessage());
        }
    }

    private static void completeInitialJoin(Player player,
                                            String dimension,
                                            Pos spawn,
                                            InitialPlayerMode mode,
                                            GatewayDimensionInstances meshInstances,
                                            InterestWindowStreamer streamer,
                                            AuthorityRouter authorityRouter,
                                            PortalEntityProjectionManager portalEntityProjectionManager,
                                            PlayerVisibilityManager playerVisibilityManager,
                                            PlayerPersistenceStore playerPersistenceStore,
                                            PlayerDimensionManager playerDimensionManager) {
        streamer.update(player.getUuid(), dimension, spawn, "initial-spawn");
        InstanceContainer spawnInstance = meshInstances.instance(dimension);
        spawnInstance.loadChunk(spawn.chunkX(), spawn.chunkZ()).join();
        if (player.getInstance() != spawnInstance) {
            player.setInstance(spawnInstance, spawn).join();
        } else {
            player.teleport(spawn);
        }
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (player.isOnline()) {
                GatewayPlayerSnapshots.applyGameMode(player, mode.gameMode(), mode.allowFlying(), mode.flying());
            }
        });
        authorityRouter.playerJoined(player, spawn);
        portalEntityProjectionManager.recordLivePlayerPose(player, spawn);
        playerVisibilityManager.playerJoined(player);
        playerPersistenceStore.saveNowAt(player, spawn, authorityRouter.authorityShardId(player.getUuid()),
                playerDimensionManager.dimension(player), "first-spawn-selected");
    }

    private static void registerOptionalSpecialMenuPacketBridges() {
        registerOptionalSpecialMenuPacketBridges(MinecraftServer.getPacketListenerManager());
    }

    static void registerOptionalSpecialMenuPacketBridges(PacketListenerManager manager) {
        // Minestom only emits PlayerPacketEvent for packets that have a registered listener.
        // Some special menu packets (notably enchant/stonecutter button clicks and beacon
        // effect selection in certain snapshots) have no default listener, which means the
        // ServerMesh packet observer never sees the user's menu action. Install no-op play
        // listeners only when Minestom has none, so we do not replace real built-in behavior.
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientClickWindowButtonPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientWindowSlotStatePacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientRecipeBookSeenRecipePacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientSetBeaconEffectPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientEntityActionPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientPlayerCommandPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientAnimationPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientSwingArmPacket");
        registerOptionalNoopPlayListener(manager, "net.minestom.server.network.packet.client.play.ClientInteractEntityPacket");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerOptionalNoopPlayListener(PacketListenerManager manager, String packetClassName) {
        try {
            Class packetClass = Class.forName(packetClassName);
            if (hasPlayListener(manager, packetClass)) {
                return;
            }
            manager.setPlayListener(packetClass, (packet, player) -> {
                // Intentionally empty. Registering the packet is enough for PlayerPacketEvent
                // to fire before this listener runs; BlockInteractionRouter handles the action.
            });
            System.out.println("[gateway] registered ServerMesh observer bridge for " + packetClassName);
        } catch (ClassNotFoundException ignored) {
            // Older/newer Minestom builds can rename or remove individual packets. The direct
            // packet handlers degrade naturally when the class is absent.
        } catch (Throwable e) {
            System.err.println("[gateway] optional special menu packet bridge unavailable for "
                    + packetClassName + ": " + e.getMessage());
        }
    }

    private static boolean hasPlayListener(PacketListenerManager manager, Class<?> packetClass) {
        if (manager == null || packetClass == null) {
            return false;
        }
        try {
            Field field = PacketListenerManager.class.getDeclaredField("listeners");
            field.setAccessible(true);
            Object value = field.get(manager);
            if (!(value instanceof Map[] maps)) {
                return false;
            }
            int index = ConnectionState.PLAY.ordinal();
            if (index < 0 || index >= maps.length || maps[index] == null) {
                return false;
            }
            return maps[index].containsKey(packetClass);
        } catch (Throwable ignored) {
            // If Minestom changes internals, avoid overriding anything unknowingly by reporting
            // that a listener exists. The gateway will then rely on the built-in event path.
            return true;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerOptionalAnvilInputListener(Object events, BlockInteractionRouter blockInteractionRouter) {
        if (events == null || blockInteractionRouter == null) {
            return;
        }
        try {
            Class eventClass = Class.forName("net.minestom.server.event.player.PlayerAnvilInputEvent");
            events.getClass()
                    .getMethod("addListener", Class.class, java.util.function.Consumer.class)
                    .invoke(events, eventClass, (java.util.function.Consumer<Object>) blockInteractionRouter::handleAnvilInputEvent);
        } catch (ClassNotFoundException ignored) {
            // Older Minestom builds may only expose ClientNameItemPacket. The raw packet path above
            // still handles rename text in that case.
        } catch (Throwable e) {
            System.err.println("[gateway] optional anvil input listener unavailable: " + e.getMessage());
        }
    }


    private static void logInitialLocationSelection(GatewayConfig config,
                                                    PlayerPersistenceStore store,
                                                    Player player,
                                                    String selectedDimension,
                                                    Pos selectedPosition) {
        if (player == null || selectedPosition == null) {
            return;
        }
        PlayerPersistenceStore.PersistedPlayerState persisted = store == null
                ? null
                : store.load(player.getUuid()).orElse(null);
        boolean usedPersisted = config.restorePersistedPlayerLocation
                && persisted != null
                && persisted.pose != null;
        String source = usedPersisted ? "persisted" : "configured-spawn";
        String savedReason = persisted == null || persisted.reason == null ? "" : persisted.reason;
        String savedAuthority = persisted == null || persisted.authorityShardId == null ? "" : persisted.authorityShardId;
        long savedAt = persisted == null ? 0L : persisted.savedAtMillis;
        System.out.printf("[gateway] initial location selected player=%s source=%s dimension=%s pos=%.2f %.2f %.2f savedReason=%s savedAuthority=%s savedAt=%d%n",
                player.getUsername(), source, selectedDimension, selectedPosition.x(), selectedPosition.y(), selectedPosition.z(),
                savedReason, savedAuthority, savedAt);
    }

    private static String initialPlayerDimension(GatewayConfig config, PlayerPersistenceStore store, Player player, PlayerDimensionManager dimensions) {
        if (config.restorePersistedPlayerLocation && store != null && player != null) {
            PlayerPersistenceStore.PersistedPlayerState persisted = store.load(player.getUuid()).orElse(null);
            if (persisted != null && persisted.dimension != null && !persisted.dimension.isBlank()) {
                return com.servermesh.common.world.MeshDimension.normalize(persisted.dimension);
            }
        }
        return dimensions == null ? com.servermesh.common.world.MeshDimension.normalize(config.defaultDimension) : dimensions.defaultDimension();
    }

    private static InitialPlayerMode initialPlayerMode(GatewayConfig config, PlayerPersistenceStore store, Player player) {
        if (store != null && player != null) {
            PlayerPersistenceStore.PersistedPlayerState persisted = store.load(player.getUuid()).orElse(null);
            if (persisted != null && persisted.gameMode != null && !persisted.gameMode.isBlank()) {
                String persistedMode = GatewayPlayerSnapshots.normalizeGameMode(persisted.gameMode);
                if (config.restorePersistedPlayerGameMode || isPlayerFileGameModeOverride(config, persisted, persistedMode)) {
                    return new InitialPlayerMode(persistedMode, persisted.allowFlying, false);
                }
            }
        }
        return new InitialPlayerMode(config.defaultGameMode, false, false);
    }

    private static boolean isPlayerFileGameModeOverride(GatewayConfig config, PlayerPersistenceStore.PersistedPlayerState persisted, String persistedMode) {
        if (persisted == null || persistedMode == null || persistedMode.isBlank()) {
            return false;
        }
        // forceGameMode is the explicit per-player escape hatch used for local testing/admin
        // overrides. It must win even if implicit player-file overrides are disabled.
        if (persisted.forceGameMode) {
            return true;
        }
        if (!config.allowPlayerFileGameModeOverrides) {
            return false;
        }
        // Old ServerMesh persistence files commonly auto-saved survival even when the gateway
        // default was creative. Do not treat survival as an implicit override unless forceGameMode
        // is set. Adventure/spectator are almost always deliberate admin tests in this phase.
        return "adventure".equals(persistedMode) || "spectator".equals(persistedMode);
    }

    private record InitialPlayerMode(String gameMode, boolean allowFlying, boolean flying) {}

    private static Pos spawnForPlayer(GatewayConfig config, PlayerPersistenceStore store, Player player) {
        if (config.restorePersistedPlayerLocation && store != null && player != null) {
            Pos persisted = store.load(player.getUuid()).map(PlayerPersistenceStore::toPos).orElse(null);
            if (persisted != null) {
                return persisted;
            }
        }
        return spawn(config);
    }

    private static Pos spawn(GatewayConfig config) {
        return new Pos(config.spawnX, config.spawnY, config.spawnZ, config.spawnYaw, config.spawnPitch);
    }

    private static GatewayConfig loadConfig() throws Exception {
        String configPath = System.getProperty("config", "gateway.json");
        Path path = Path.of(configPath);
        if (!Files.exists(path)) {
            GatewayConfig defaults = new GatewayConfig();
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(
                    path.toFile(), GatewayConfigLayout.starter(MAPPER, defaults));
            System.out.println("[gateway] wrote grouped v2 default config to " + path.toAbsolutePath());
            return defaults;
        }
        try {
            GatewayConfigMigration.Audit audit = GatewayConfigMigration.audit(MAPPER, path);
            if (!audit.missing().isEmpty()) {
                System.out.printf("[gateway] config audit: %d absent settings inherit current Java defaults: %s%n",
                        audit.missing().size(), GatewayConfigMigration.compactKeys(audit.missing()));
                System.out.printf("[gateway] config audit: review %s (live gateway.json was NOT modified)%n",
                        audit.preview().toAbsolutePath());
            }
            if (!audit.unknown().isEmpty()) {
                System.err.printf("[gateway] config audit: %d unrecognized settings preserved but ignored: %s%n",
                        audit.unknown().size(), GatewayConfigMigration.compactKeys(audit.unknown()));
            }
            if (audit.organizedPreviewExists() && !GatewayConfigLayout.isGrouped(MAPPER.readTree(path.toFile()))) {
                System.out.printf("[gateway] config audit: grouped v2 layout available for review: %s "
                                + "(live gateway.json untouched)%n", audit.organizedPreview().toAbsolutePath());
            }
        } catch (Exception e) {
            // A migration preview is best-effort maintenance. Never refuse to
            // start a valid server merely because its config directory is read-only.
            System.err.println("[gateway] config audit skipped (live config unchanged): " + e.getMessage());
        }
        // Preserve all flat GatewayConfig fields internally. Grouped JSON v2
        // is parsed to the same runtime values before Jackson binding.
        return MAPPER.treeToValue(
                GatewayConfigLayout.flatten(MAPPER, MAPPER.readTree(path.toFile())),
                GatewayConfig.class);
    }
}
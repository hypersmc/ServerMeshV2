package com.servermesh.paper.plugin;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.ChunkKey;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.nodeapi.transport.PersistentNodeStatusClient;
import com.servermesh.common.security.MeshTls;
import com.servermesh.common.security.MeshAutoNodeSecurity;
import com.servermesh.paper.backend.BackendPlayerSessionService;
import com.servermesh.paper.block.BlockMutationService;
import com.servermesh.paper.blockdata.PaperBlockDataCommandDispatcher;
import com.servermesh.paper.blockentity.PaperBlockEntityService;
import com.servermesh.paper.chunk.PaperChunkSnapshotService;
import com.servermesh.paper.command.TestBlocksCommand;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.config.PaperConfigMigration;
import com.servermesh.paper.entity.PaperEntityService;
import com.servermesh.paper.event.PaperWorldEventListener;
import com.servermesh.paper.http.PaperNodeActionService;
import com.servermesh.paper.transport.NativeChunkDataClient;
import com.servermesh.paper.live.PaperLiveDeltaService;
import com.servermesh.paper.player.PaperPlayerAuthorityService;
import com.servermesh.paper.portal.PaperPortalService;
import com.servermesh.paper.workstation.WorkstationActionService;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal Paper-backed implementation of the ServerMesh v0 node HTTP/JSON contract.
 *
 * This is intentionally a spike, not a full plugin-compatibility solution. It proves that the
 * gateway can stream chunks and route block/player/entity operations to a Paper server through the
 * same node API used by the current demo node. The real Minecraft clients still connect to the
 * gateway, not to Paper.
 */
public final class ServerMeshPaperAdapterPlugin extends JavaPlugin {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private PaperNodeConfig config;
    private final AtomicLong blockEntityRevisionSequence = new AtomicLong();

    private final Map<Long, Long> simulationChunkTickets = new ConcurrentHashMap<>();
    private PersistentNodeStatusClient persistentTransport;
    private NativeChunkDataClient nativeChunkData;
    private TestBlocksCommand testBlocksCommand;
    private PaperBlockDataCommandDispatcher blockDataCommands;
    private PaperBlockEntityService blockEntities;
    private PaperChunkSnapshotService chunkSnapshots;
    private WorkstationActionService workstationActions;
    private BlockMutationService blockMutations;
    private PaperPlayerAuthorityService players;
    private BackendPlayerSessionService backendPlayers;
    private PaperEntityService entities;
    private PaperLiveDeltaService liveDeltas;
    private PaperPortalService portals;
    private PaperNodeActionService nodeActions;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PaperConfigMigration.audit(this);
        reloadLocalConfig();
        if (!config.persistentTransportEnabled
                || !getConfig().getBoolean("nativeChunkTransport.enabled", false)) {
            getLogger().severe("0.2.6.13 requires persistentTransport.enabled=true "
                    + "and nativeChunkTransport.enabled=true; all HTTP mesh endpoints are disabled.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        try {
            if (MeshTls.manualEnvironmentPresent()) {
                MeshTls.context(); // advanced, externally managed certificates
            } else {
                String token = getConfig().getString("meshSecurity.enrollmentToken", "").trim();
                var identity = MeshAutoNodeSecurity.prepare(getDataFolder().toPath(),
                        config.gatewayTransportHost, config.gatewayTransportPort,
                        config.shardId, token);
                MeshTls.installAuto(identity, false);
            }
        } catch (Exception e) {
            getLogger().severe("ServerMesh automatic mTLS setup failed: " + e.getMessage()
                    + ". Copy this shard's enrollment token from Gateway's "
                    + "servermesh-security/enrollment-tokens.json to "
                    + "meshSecurity.enrollmentToken and restart this Paper container.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        players = new PaperPlayerAuthorityService(
                () -> config,
                touch -> touchSimulationChunkAt(touch.x(), touch.z(), touch.reason()));
        backendPlayers = new BackendPlayerSessionService(this, () -> config, players);
        Bukkit.getPluginManager().registerEvents(backendPlayers, this);
        if (config.backendPlayerSessionsEnabled && Bukkit.getOnlineMode()) {
            getLogger().severe("Real backend Paper players are enabled, but this private Paper listener is online-mode=true. "
                    + "Set online-mode=false, keep the Minecraft port private, and let the public ServerMesh gateway authenticate clients.");
        }
        entities = new PaperEntityService(
                this,
                () -> config,
                this::world,
                () -> persistentTransport,
                touch -> touchSimulationChunkAt(touch.x(), touch.z(), touch.reason()));
        liveDeltas = new PaperLiveDeltaService(
                this,
                () -> config,
                this::world,
                () -> persistentTransport,
                () -> blockEntities,
                () -> entities,
                this::markChunkDirty);
        blockDataCommands = new PaperBlockDataCommandDispatcher(this, () -> config);
        blockEntities = new PaperBlockEntityService(
                this,
                MAPPER,
                () -> config,
                this::world,
                this::touchSimulationChunk,
                this::markChunkDirty,
                blockDataCommands::dispatchSilentBlockDataCommand,
                blockEntityRevisionSequence,
                liveDeltas::publishBlockEntityDelta,
                liveDeltas::nextBlockEntityDeltaSequence,
                liveDeltas::scheduleBrewingStandBlockEntityDeltas,
                liveDeltas::scheduleCrafterDeltaIfPresent,
                key -> {
                    if (workstationActions != null) {
                        workstationActions.clearBeaconSelection(key);
                    }
                });
        chunkSnapshots = new PaperChunkSnapshotService(
                this,
                () -> config,
                this::world,
                this::touchSimulationChunk,
                new PaperChunkSnapshotService.BlockEntitySnapshotProvider() {
                    @Override
                    public com.servermesh.common.blockentity.BlockEntitySnapshot snapshot(
                            org.bukkit.block.Block block) {
                        return blockEntities.blockEntitySnapshot(block);
                    }

                    @Override
                    public boolean supports(org.bukkit.Material material) {
                        return blockEntities.supportsChunkSnapshotBlockEntity(material);
                    }
                });
        testBlocksCommand = new TestBlocksCommand(
                this,
                () -> config,
                this::world,
                this::clearChunkCache,
                liveDeltas::publishBlockDelta,
                liveDeltas::publishBlockEntityDelta,
                this::markChunkDirty,
                this::bumpBlockEntityRevision,
                this::blockEntitySnapshot,
                liveDeltas::nextBlockEntityDeltaSequence);
        workstationActions = new WorkstationActionService(
                this,
                () -> config,
                this::world,
                this::touchSimulationChunk,
                blockDataCommands::dispatchSilentBlockDataCommand,
                blockEntityRevisionSequence::incrementAndGet);
        blockMutations = new BlockMutationService(
                this,
                () -> config,
                this::world,
                this::touchSimulationChunk,
                this::markChunkDirty,
                this::makeChunkSnapshot,
                liveDeltas::publishBlockDelta,
                liveDeltas::publishBlockEntityDelta,
                this::removeBlockEntityRevision,
                liveDeltas::schedulePhysicsResync,
                entities::scheduleNearbyItemEntityDeltas,
                liveDeltas::scheduleLiveBlockEntityDelta,
                liveDeltas::nextBlockEntityDeltaSequence);
        blockMutations.setControllingBackendPlayer(backendPlayers::isControllingBackendPlayer);
        portals = new PaperPortalService(
                this,
                () -> config,
                this::world,
                this::touchSimulationChunk,
                this::markChunkDirty);
        nodeActions = new PaperNodeActionService(
                MAPPER,
                () -> config,
                this::world,
                this::runSync,
                this::touchSimulationChunk,
                () -> simulationChunkTickets.size(),
                chunkSnapshots,
                blockEntities,
                workstationActions,
                blockMutations,
                players,
                backendPlayers,
                entities,
                liveDeltas,
                portals);
        // Capture Bukkit world metadata on the server thread; shard STATUS reads
        // an immutable copy instead of making off-thread Bukkit API calls.
        nodeActions.refreshWorldIdentity();
        Bukkit.getScheduler().runTaskTimer(this, nodeActions::refreshWorldIdentity, 20L, 20L);
        // No Paper HTTP API is bound in TCP-only mode. All node calls use
        // the outbound mutually authenticated persistent and chunk sockets.
        startPersistentTransport();
        try {
            startNativeChunkTransport();
        } catch (IllegalArgumentException e) {
            getLogger().severe("Native chunk TCP cannot start: " + e.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        Bukkit.getPluginManager().registerEvents(new PaperWorldEventListener(
                this,
                () -> config,
                blockEntities,
                entities,
                liveDeltas,
                this::markChunkDirty,
                this::removeBlockEntityRevision,
                this::touchSimulationChunk), this);
        startSimulationChunkTicketCleanup();
        startBackendPlayerTicketCleanup();
        backendPlayers.startStateMirror();
        startPlayerSurvivalStateTick();
        entities.startLiveEntityDeltaStream();
        getLogger().info("ServerMesh Paper adapter ready: version=" + getDescription().getVersion()
                + " shard=" + config.shardId
                + " transport=mtls://" + config.gatewayTransportHost + ":" + config.gatewayTransportPort
                + " world=" + config.worldName + " bounds=" + config.bounds
                + " snapshotY=" + config.snapshotRangeDescription(world())
                + " chunkCache=" + (config.chunkSnapshotCacheEnabled ? "enabled" : "disabled")
                + " liveBlockDeltas=" + (config.liveBlockDeltasEnabled ? "enabled" : "disabled")
                + " liveEntityDeltas=" + (config.liveEntityDeltasEnabled ? "enabled" : "disabled")
                + " simulationTickets=" + (config.simulationChunkTicketsEnabled ? "enabled" : "disabled")
                + " backendPlayers=" + (config.backendPlayerSessionsEnabled ? "enabled" : "disabled")
                + " backendOnlineModeCompatible=" + (!Bukkit.getOnlineMode())
                + " commandRoots=" + config.commandConsoleProxyAllowedRoots);
    }

    @Override
    public void onDisable() {
        if (backendPlayers != null) {
            backendPlayers.shutdown();
        }
        if (nativeChunkData != null) {
            nativeChunkData.close();
            nativeChunkData = null;
        }
        if (persistentTransport != null) {
            persistentTransport.close();
            persistentTransport = null;
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String @NotNull [] args) {
        if (command.getName().equalsIgnoreCase("servermeshbackend")) {
            return handleBackendPlayerProofCommand(sender);
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            reloadLocalConfig();
            clearChunkCache("config reload");
            sender.sendMessage("ServerMesh Paper adapter config reloaded. Restart the Paper server to change host/controlPort.");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("clearcache")) {
            clearChunkCache("manual command");
            sender.sendMessage("ServerMesh Paper adapter chunk snapshot cache cleared.");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("testblocks")) {
            return handleTestBlocksCommand(sender, args);
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("testportal")) {
            return handleTestPortalCommand(sender, args);
        }
        sender.sendMessage("ServerMesh Paper Adapter");
        sender.sendMessage("shard=" + config.shardId + " transport=mtls://" + config.gatewayTransportHost + ":" + config.gatewayTransportPort);
        sender.sendMessage("authorityPlayers=" + players.authorityCount() + " shadows=" + players.shadowCount() + " prepared=" + players.preparedCount());
        sender.sendMessage("realBackendPlayers=" + backendPlayers.activeCount() + " pendingTickets=" + backendPlayers.pendingTicketCount()
                + " admitted=" + backendPlayers.admittedCount() + " onlineModeCompatible=" + (!Bukkit.getOnlineMode()));
        sender.sendMessage("chunkCache=" + chunkSnapshots.cacheEntries() + " hits=" + chunkSnapshots.cacheHits() + " misses=" + chunkSnapshots.cacheMisses());
        sender.sendMessage("commands: /servermeshpaper reload | clearcache | testblocks [x y z] | testblocks clear [x y z] | testportal [clear] [pair] [x y z] [axis=x|z]");
        sender.sendMessage("testblocks includes a GUI/block-entity grid for Paper-backed containers and visual GUI shell blocks.");
        sender.sendMessage("testportal creates a deterministic portal scene; pair mode maps one canonical Overworld coordinate to the linked Nether coordinate.");
        return true;
    }

    private boolean handleBackendPlayerProofCommand(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This proof command requires a real Bukkit Player sender.");
            return true;
        }
        sender.sendMessage("ServerMesh real backend player proof");
        sender.sendMessage("sender instanceof Player = true");
        sender.sendMessage("registeredBackendSession=" + backendPlayers.isBackendPlayer(player.getUniqueId()));
        sender.sendMessage("Bukkit.getPlayer(uuid)==sender=" + (Bukkit.getPlayer(player.getUniqueId()) == player));
        sender.sendMessage("uuid=" + player.getUniqueId() + " name=" + player.getName());
        sender.sendMessage("bukkitClass=" + player.getClass().getName());
        sender.sendMessage("world=" + player.getWorld().getName() + " position="
                + String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", player.getX(), player.getY(), player.getZ()));
        return true;
    }

    private boolean handleTestBlocksCommand(CommandSender sender, String[] args) {
        return testBlocksCommand.handle(sender, args);
    }

    private boolean handleTestPortalCommand(CommandSender sender, String[] args) {
        return testBlocksCommand.handlePortal(sender, args);
    }


    private void startPersistentTransport() {
        if (!config.persistentTransportEnabled) {
            getLogger().info("Persistent mesh transport disabled for shard " + config.shardId);
            return;
        }
        persistentTransport = new PersistentNodeStatusClient(
                MAPPER,
                config.shardId,
                "paper-adapter",
                config.gatewayTransportHost,
                config.gatewayTransportPort,
                config.persistentStatusIntervalMillis,
                nodeActions::buildStatusSnapshot,
                nodeActions::handlePersistentRequest
        );
        persistentTransport.start();
    }

    private void startNativeChunkTransport() {
        if (!getConfig().getBoolean("nativeChunkTransport.enabled", false)) {
            return;
        }
        if (!config.persistentTransportEnabled) {
            throw new IllegalArgumentException("native chunk TCP requires persistentTransport.enabled=true");
        }
        String secret = getConfig().getString("nativeChunkTransport.sharedSecret", "");
        if (secret == null || secret.isBlank()) {
            if (MeshTls.manualEnvironmentPresent()) {
                throw new IllegalArgumentException("nativeChunkTransport.sharedSecret is required "
                        + "when using externally managed mTLS certificates");
            }
            // Native chunks already run inside authenticated TLS, but retain
            // their independent challenge HMAC. Auto-mode uses this shard's
            // existing private enrollment token, so hosts need no second
            // manually synchronized secret across multiple containers.
            secret = getConfig().getString("meshSecurity.enrollmentToken", "").trim();
            com.servermesh.common.security.MeshEnrollmentProtocol.validateToken(secret);
            getLogger().info("Native chunk HMAC using this shard's automatic enrollment key");
        }
        nativeChunkData = new NativeChunkDataClient(
                config.shardId, config.gatewayTransportHost, config.gatewayTransportPort,
                secret, MAPPER, new NativeChunkDataClient.SnapshotSupplier() {
                    @Override
                    public com.servermesh.common.world.ChunkSnapshot get(
                            com.servermesh.common.world.ChunkSnapshotRequest request) throws Exception {
                        return nodeActions.chunkSnapshot(request);
                    }

                    @Override
                    public Object prepare(com.servermesh.common.world.ChunkSnapshotRequest request)
                            throws Exception {
                        return nodeActions.prepareNativeChunk(request);
                    }

                    @Override
                    public com.servermesh.common.world.ChunkSnapshot complete(Object prepared) {
                        return nodeActions.completeNativeChunk(
                                (PaperChunkSnapshotService.PreparedNativeChunk) prepared);
                    }
                }, config.chunkPipelineTimingsEnabled, getLogger()::info);
        nativeChunkData.start();
        getLogger().info("Native chunk TCP enabled (separate connection to gateway "
                + config.gatewayTransportHost + ":" + config.gatewayTransportPort + ")");
    }

    private void reloadLocalConfig() {
        this.config = PaperNodeConfig.from(getConfig());
    }

    private void startBackendPlayerTicketCleanup() {
        Bukkit.getScheduler().runTaskTimer(this, backendPlayers::cleanupExpired, 20L, 20L);
    }

    private void startPlayerSurvivalStateTick() {
        Bukkit.getScheduler().runTaskTimer(this, () -> players.tickSurvivalState(System.currentTimeMillis()), 20L, 20L);
    }

    private void startSimulationChunkTicketCleanup() {
        if (!config.simulationChunkTicketsEnabled) {
            return;
        }
        long intervalTicks = Math.max(20L, config.simulationChunkTicketCleanupIntervalMillis / 50L);
        Bukkit.getScheduler().runTaskTimer(this, this::cleanupSimulationChunkTickets, intervalTicks, intervalTicks);
    }

    private void touchSimulationChunkAt(double x, double z, String reason) {
        int chunkX = Math.floorDiv((int) Math.floor(x), 16);
        int chunkZ = Math.floorDiv((int) Math.floor(z), 16);
        touchSimulationChunksAround(chunkX, chunkZ, config.simulationChunkTicketRadiusChunks, reason);
    }

    private void touchSimulationChunksAround(int centerChunkX, int centerChunkZ, int radiusChunks, String reason) {
        int radius = Math.max(0, radiusChunks);
        if (!config.simulationChunkTicketsEnabled) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(this, () -> touchSimulationChunksAround(centerChunkX, centerChunkZ, radius, reason));
            return;
        }
        for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
            for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                if (!config.ownsChunkWithOverlap(cx, cz)) continue;
                touchSimulationChunk(cx, cz, reason);
            }
        }
    }

    private void touchSimulationChunk(int chunkX, int chunkZ, String reason) {
        if (!config.simulationChunkTicketsEnabled) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(this, () -> touchSimulationChunk(chunkX, chunkZ, reason));
            return;
        }
        if (!config.ownsChunkWithOverlap(chunkX, chunkZ)) {
            return;
        }
        World world = world();
        if (config.loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        chunk.addPluginChunkTicket(this);
        if (config.simulationChunkTicketsForceLoaded) {
            chunk.setForceLoaded(true);
        }
        long packed = new ChunkKey(chunkX, chunkZ).packed();
        simulationChunkTickets.put(packed, System.currentTimeMillis() + config.simulationChunkTicketTtlMillis);
    }

    private void cleanupSimulationChunkTickets() {
        if (!config.simulationChunkTicketsEnabled || simulationChunkTickets.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        World world;
        try {
            world = world();
        } catch (Exception ignored) {
            return;
        }
        for (Map.Entry<Long, Long> entry : List.copyOf(simulationChunkTickets.entrySet())) {
            if (entry.getValue() > now) {
                continue;
            }
            long packed = entry.getKey();
            if (!simulationChunkTickets.remove(packed, entry.getValue())) {
                continue;
            }
            int chunkX = (int) (packed >> 32);
            int chunkZ = (int) packed;
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                continue;
            }
            Chunk chunk = world.getChunkAt(chunkX, chunkZ);
            chunk.removePluginChunkTicket(this);
            if (config.simulationChunkTicketsForceLoaded) {
                chunk.setForceLoaded(false);
            }
        }
    }

    private World world() {
        World world = Bukkit.getWorld(config.worldName);
        if (world == null) {
            throw new IllegalStateException("Paper world not loaded: " + config.worldName);
        }
        return world;
    }

    private <T> T runSync(PaperNodeActionService.ThrowingSupplier<T> supplier) throws Exception {
        if (Bukkit.isPrimaryThread()) {
            return supplier.get();
        }
        Future<T> future = Bukkit.getScheduler().callSyncMethod(this, supplier::get);
        return future.get(10L, TimeUnit.SECONDS);
    }

    private ChunkSnapshot makeChunkSnapshot(int chunkX, int chunkZ) {
        return chunkSnapshots.makeChunkSnapshot(chunkX, chunkZ);
    }

    private BlockEntitySnapshot blockEntitySnapshot(org.bukkit.block.Block block) {
        return blockEntities.blockEntitySnapshot(block);
    }

    private long bumpBlockEntityRevision(org.bukkit.block.Block block) {
        return blockEntities.bumpBlockEntityRevision(block);
    }

    private void removeBlockEntityRevision(int x, int y, int z) {
        blockEntities.removeBlockEntityRevision(x, y, z);
    }


    private void markChunkDirty(int chunkX, int chunkZ) {
        chunkSnapshots.markDirty(chunkX, chunkZ);
    }

    private void clearChunkCache(String reason) {
        chunkSnapshots.clear(reason);
    }

}

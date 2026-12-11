package com.servermesh.paper.config;

import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.world.MeshDimension;

import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public final class PaperNodeConfig {
    public final String shardId;
    public final String dimension;
    public final String host;
    public final int controlPort;
    public final String worldName;
    public final RegionBounds bounds;
    public final int overlapChunks;
    public final Integer configuredSnapshotMinY;
    public final Integer configuredSnapshotMaxY;
    public final boolean loadChunksOnDemand;
    public final List<String> commandConsoleProxyAllowedRoots;
    public final boolean backendPlayerSessionsEnabled;
    public final String backendPlayerAdvertisedHost;
    public final int backendPlayerAdvertisedPort;
    public final long backendPlayerTicketTtlMillis;
    public final boolean backendPlayerHideJoinQuitMessages;
    public final String backendPlayerSyntheticPrefix;
    public final boolean fireServerMeshBlockMutationEvent;
    public final boolean streamPaperEntities;
    /** Use a Bukkit section snapshot to skip full-air vertical sections during snapshot capture. */
    public final boolean chunkSnapshotSkipEmptySections;
    /** Native TCP only: assemble immutable palette on encoding threads. */
    public final boolean chunkNativeAsyncAssemblyEnabled;
    /** Opt-in per-stage Paper snapshot and native TCP timing summaries. */
    public final boolean chunkPipelineTimingsEnabled;
    public final boolean chunkSnapshotCacheEnabled;
    public final long chunkSnapshotCacheTtlMillis;
    public final int chunkSnapshotCacheMaxEntries;
    public final boolean prewarmBuildsSnapshotCache;
    public final boolean persistentTransportEnabled;
    public final String gatewayTransportHost;
    public final int gatewayTransportPort;
    public final long persistentStatusIntervalMillis;
    public final boolean liveBlockDeltasEnabled;
    public final boolean liveBlockDeltasDebug;
    public final boolean simulationChunkTicketsEnabled;
    public final int simulationChunkTicketRadiusChunks;
    public final long simulationChunkTicketTtlMillis;
    public final long simulationChunkTicketCleanupIntervalMillis;
    public final boolean simulationChunkTicketsForceLoaded;
    public final boolean liveEntityDeltasEnabled;
    public final boolean liveEntityDeltasDebug;
    public final boolean beaconWorkstationDebug;
    public final boolean crafterBlockDataDebug;
    public final long liveEntityDeltaIntervalTicks;
    public final long liveEntityDeltaPeriodicRefreshTicks;
    public final double liveEntityDeltaMoveEpsilonBlocks;
    public final int liveEntityDeltaMaxEntitiesPerTick;
    public final int portalResolveSearchRadiusBlocks;
    public final int portalResolveVerticalSearchBlocks;
    public final boolean portalAutoCreateNetherPortals;

    private PaperNodeConfig(String shardId,
                            String dimension,
                            String host,
                            int controlPort,
                            String worldName,
                            RegionBounds bounds,
                            int overlapChunks,
                            Integer configuredSnapshotMinY,
                            Integer configuredSnapshotMaxY,
                            boolean loadChunksOnDemand,
                            List<String> commandConsoleProxyAllowedRoots,
                            boolean backendPlayerSessionsEnabled,
                            String backendPlayerAdvertisedHost,
                            int backendPlayerAdvertisedPort,
                            long backendPlayerTicketTtlMillis,
                            boolean backendPlayerHideJoinQuitMessages,
                            String backendPlayerSyntheticPrefix,
                            boolean fireServerMeshBlockMutationEvent,
                            boolean streamPaperEntities,
                            boolean chunkSnapshotSkipEmptySections,
                            boolean chunkNativeAsyncAssemblyEnabled,
                            boolean chunkPipelineTimingsEnabled,
                            boolean chunkSnapshotCacheEnabled,
                            long chunkSnapshotCacheTtlMillis,
                            int chunkSnapshotCacheMaxEntries,
                            boolean prewarmBuildsSnapshotCache,
                            boolean persistentTransportEnabled,
                            String gatewayTransportHost,
                            int gatewayTransportPort,
                            long persistentStatusIntervalMillis,
                            boolean liveBlockDeltasEnabled,
                            boolean liveBlockDeltasDebug,
                            boolean simulationChunkTicketsEnabled,
                            int simulationChunkTicketRadiusChunks,
                            long simulationChunkTicketTtlMillis,
                            long simulationChunkTicketCleanupIntervalMillis,
                            boolean simulationChunkTicketsForceLoaded,
                            boolean liveEntityDeltasEnabled,
                            boolean liveEntityDeltasDebug,
                            boolean beaconWorkstationDebug,
                            boolean crafterBlockDataDebug,
                            long liveEntityDeltaIntervalTicks,
                            long liveEntityDeltaPeriodicRefreshTicks,
                            double liveEntityDeltaMoveEpsilonBlocks,
                            int liveEntityDeltaMaxEntitiesPerTick,
                            int portalResolveSearchRadiusBlocks,
                            int portalResolveVerticalSearchBlocks,
                            boolean portalAutoCreateNetherPortals) {
        this.shardId = shardId;
        this.dimension = MeshDimension.normalize(dimension);
        this.host = host;
        this.controlPort = controlPort;
        this.worldName = worldName;
        this.bounds = bounds;
        this.overlapChunks = overlapChunks;
        this.configuredSnapshotMinY = configuredSnapshotMinY;
        this.configuredSnapshotMaxY = configuredSnapshotMaxY;
        this.loadChunksOnDemand = loadChunksOnDemand;
        this.commandConsoleProxyAllowedRoots = normalizeCommandRoots(commandConsoleProxyAllowedRoots);
        this.backendPlayerSessionsEnabled = backendPlayerSessionsEnabled;
        this.backendPlayerAdvertisedHost = backendPlayerAdvertisedHost == null || backendPlayerAdvertisedHost.isBlank()
                ? "127.0.0.1" : backendPlayerAdvertisedHost.trim();
        this.backendPlayerAdvertisedPort = backendPlayerAdvertisedPort >= 1 && backendPlayerAdvertisedPort <= 65535
                ? backendPlayerAdvertisedPort : 0;
        this.backendPlayerTicketTtlMillis = Math.max(2000L, backendPlayerTicketTtlMillis);
        this.backendPlayerHideJoinQuitMessages = backendPlayerHideJoinQuitMessages;
        this.backendPlayerSyntheticPrefix = normalizeSyntheticPrefix(backendPlayerSyntheticPrefix);
        this.fireServerMeshBlockMutationEvent = fireServerMeshBlockMutationEvent;
        this.streamPaperEntities = streamPaperEntities;
        this.chunkSnapshotSkipEmptySections = chunkSnapshotSkipEmptySections;
        this.chunkNativeAsyncAssemblyEnabled = chunkNativeAsyncAssemblyEnabled;
        this.chunkPipelineTimingsEnabled = chunkPipelineTimingsEnabled;
        this.chunkSnapshotCacheEnabled = chunkSnapshotCacheEnabled;
        this.chunkSnapshotCacheTtlMillis = Math.max(250L, chunkSnapshotCacheTtlMillis);
        this.chunkSnapshotCacheMaxEntries = Math.max(16, chunkSnapshotCacheMaxEntries);
        this.prewarmBuildsSnapshotCache = prewarmBuildsSnapshotCache;
        this.persistentTransportEnabled = persistentTransportEnabled;
        this.gatewayTransportHost = gatewayTransportHost == null || gatewayTransportHost.isBlank() ? "127.0.0.1" : gatewayTransportHost;
        this.gatewayTransportPort = gatewayTransportPort;
        this.persistentStatusIntervalMillis = Math.max(100L, persistentStatusIntervalMillis);
        this.liveBlockDeltasEnabled = liveBlockDeltasEnabled;
        this.liveBlockDeltasDebug = liveBlockDeltasDebug;
        this.simulationChunkTicketsEnabled = simulationChunkTicketsEnabled;
        this.simulationChunkTicketRadiusChunks = Math.max(0, simulationChunkTicketRadiusChunks);
        this.simulationChunkTicketTtlMillis = Math.max(1000L, simulationChunkTicketTtlMillis);
        this.simulationChunkTicketCleanupIntervalMillis = Math.max(1000L, simulationChunkTicketCleanupIntervalMillis);
        this.simulationChunkTicketsForceLoaded = simulationChunkTicketsForceLoaded;
        this.liveEntityDeltasEnabled = liveEntityDeltasEnabled;
        this.liveEntityDeltasDebug = liveEntityDeltasDebug;
        this.beaconWorkstationDebug = beaconWorkstationDebug;
        this.crafterBlockDataDebug = crafterBlockDataDebug;
        this.liveEntityDeltaIntervalTicks = Math.max(1L, liveEntityDeltaIntervalTicks);
        this.liveEntityDeltaPeriodicRefreshTicks = Math.max(1L, liveEntityDeltaPeriodicRefreshTicks);
        this.liveEntityDeltaMoveEpsilonBlocks = Math.max(0.0D, liveEntityDeltaMoveEpsilonBlocks);
        this.liveEntityDeltaMaxEntitiesPerTick = Math.max(16, liveEntityDeltaMaxEntitiesPerTick);
        this.portalResolveSearchRadiusBlocks = Math.max(0, portalResolveSearchRadiusBlocks);
        this.portalResolveVerticalSearchBlocks = Math.max(0, portalResolveVerticalSearchBlocks);
        this.portalAutoCreateNetherPortals = portalAutoCreateNetherPortals;
    }

    public static PaperNodeConfig from(FileConfiguration config) {
        RegionBounds bounds = new RegionBounds(
                config.getInt("bounds.minX", -30000000),
                config.getInt("bounds.maxX", 30000000),
                config.getInt("bounds.minZ", -30000000),
                config.getInt("bounds.maxZ", 30000000)
        );
        Integer minY = parseOptionalHeight(config.get("snapshotMinY"));
        Integer maxY = parseOptionalHeight(config.get("snapshotMaxY"));
        if (minY != null && maxY != null && maxY < minY) {
            int tmp = minY;
            minY = maxY;
            maxY = tmp;
        }
        return new PaperNodeConfig(
                config.getString("shardId", "east"),
                MeshDimension.normalize(config.getString("dimension", MeshDimension.inferFromWorldName(config.getString("world", "world")))),
                config.getString("host", "127.0.0.1"),
                config.getInt("controlPort", 25611),
                config.getString("world", "world"),
                bounds,
                config.getInt("overlapChunks", 2),
                minY,
                maxY,
                config.getBoolean("loadChunksOnDemand", true),
                configuredCommandRoots(config),
                config.getBoolean("backendPlayerSessions.enabled", true),
                config.getString("backendPlayerSessions.advertisedHost", "127.0.0.1"),
                config.getInt("backendPlayerSessions.advertisedPort", 0),
                config.getLong("backendPlayerSessions.ticketTtlMillis", 10000L),
                config.getBoolean("backendPlayerSessions.hideJoinQuitMessages", true),
                config.getString("backendPlayerSessions.syntheticUsernamePrefix", "SM"),
                config.getBoolean("fireServerMeshBlockMutationEvent", true),
                config.getBoolean("streamPaperEntities", true),
                config.getBoolean("chunkSnapshotCache.skipEmptySections", true),
                config.getBoolean("chunkNativeAsyncAssemblyEnabled", true),
                config.getBoolean("chunkPipelineTimingsEnabled", false),
                config.getBoolean("chunkSnapshotCache.enabled", true),
                config.getLong("chunkSnapshotCache.ttlMillis", 30000L),
                config.getInt("chunkSnapshotCache.maxEntries", 768),
                config.getBoolean("chunkSnapshotCache.buildDuringPrewarm", false),
                config.getBoolean("persistentTransport.enabled", true),
                config.getString("persistentTransport.gatewayHost", "127.0.0.1"),
                config.getInt("persistentTransport.gatewayPort", 25700),
                config.getLong("persistentTransport.statusIntervalMillis", 500L),
                config.getBoolean("liveBlockDeltas.enabled", true),
                config.getBoolean("liveBlockDeltas.debug", false),
                config.getBoolean("simulationChunkTickets.enabled", true),
                config.getInt("simulationChunkTickets.radiusChunks", 2),
                config.getLong("simulationChunkTickets.ttlMillis", 15000L),
                config.getLong("simulationChunkTickets.cleanupIntervalMillis", 2000L),
                config.getBoolean("simulationChunkTickets.forceLoaded", false),
                config.getBoolean("liveEntityDeltas.enabled", true),
                config.getBoolean("liveEntityDeltas.debug", false),
                config.getBoolean("beaconWorkstationDebug", false),
                config.getBoolean("crafterBlockDataDebug", false),
                config.getLong("liveEntityDeltas.intervalTicks", 2L),
                config.getLong("liveEntityDeltas.periodicRefreshTicks", 20L),
                config.getDouble("liveEntityDeltas.moveEpsilonBlocks", 0.03D),
                config.getInt("liveEntityDeltas.maxEntitiesPerTick", 512),
                config.getInt("portalResolve.searchRadiusBlocks", 128),
                config.getInt("portalResolve.verticalSearchBlocks", 32),
                config.getBoolean("portalResolve.autoCreateNetherPortals", true)
        );
    }


    private static List<String> configuredCommandRoots(FileConfiguration config) {
        List<String> configured = config.getStringList("playerCommandConsoleProxy.allowedRoots");
        if (configured == null || configured.isEmpty()) {
            return List.of("help", "list", "version", "ver", "plugins", "pl", "seed", "say", "me", "msg", "tell", "w");
        }
        return configured;
    }

    private static String normalizeSyntheticPrefix(String raw) {
        String value = raw == null ? "SM" : raw.replaceAll("[^A-Za-z0-9_]", "");
        if (value.isBlank()) value = "SM";
        return value.substring(0, Math.min(4, value.length()));
    }

    private static List<String> normalizeCommandRoots(List<String> roots) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (roots != null) {
            for (String root : roots) {
                if (root == null) continue;
                String value = root.trim().toLowerCase(Locale.ROOT);
                while (value.startsWith("/")) value = value.substring(1).trim();
                int space = value.indexOf(' ');
                if (space >= 0) value = value.substring(0, space);
                int namespace = value.indexOf(':');
                if (namespace >= 0 && namespace + 1 < value.length()) value = value.substring(namespace + 1);
                if (!value.isBlank()) normalized.add(value);
            }
        }
        return List.copyOf(normalized);
    }

    private static Integer parseOptionalHeight(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number number) return number.intValue();
        String value = raw.toString().trim();
        if (value.isEmpty() || value.equalsIgnoreCase("auto") || value.equalsIgnoreCase("default")) {
            return null;
        }
        return Integer.parseInt(value);
    }

    public int effectiveSnapshotMinY(World world) {
        return Math.max(configuredSnapshotMinY == null ? world.getMinHeight() : configuredSnapshotMinY, world.getMinHeight());
    }

    public int effectiveSnapshotMaxYInclusive(World world) {
        int configured = configuredSnapshotMaxY == null ? world.getMaxHeight() - 1 : configuredSnapshotMaxY;
        return Math.min(configured, world.getMaxHeight() - 1);
    }

    public String snapshotRangeDescription(World world) {
        return effectiveSnapshotMinY(world) + ".." + effectiveSnapshotMaxYInclusive(world)
                + (configuredSnapshotMinY == null || configuredSnapshotMaxY == null ? " (auto-clamped)" : "");
    }

    public boolean ownsBlockStrict(double x, double z) {
        return bounds.containsBlock(x, z);
    }

    public boolean ownsChunkWithOverlap(int chunkX, int chunkZ) {
        if (bounds.containsChunkCenter(chunkX, chunkZ)) return true;
        int minChunkX = Math.floorDiv(bounds.minX(), 16) - overlapChunks;
        int maxChunkX = Math.floorDiv(bounds.maxX(), 16) + overlapChunks;
        int minChunkZ = Math.floorDiv(bounds.minZ(), 16) - overlapChunks;
        int maxChunkZ = Math.floorDiv(bounds.maxZ(), 16) + overlapChunks;
        return chunkX >= minChunkX && chunkX <= maxChunkX && chunkZ >= minChunkZ && chunkZ <= maxChunkZ;
    }
}
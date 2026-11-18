package com.servermesh.paper.chunk;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.diagnostics.ChunkPipelineTimings;
import com.servermesh.common.world.ChunkBiome;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkKey;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.paper.config.PaperNodeConfig;

import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Handles Paper chunk snapshot building, caching, and dirty invalidation. */
public final class PaperChunkSnapshotService {
    @FunctionalInterface
    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }

    public interface BlockEntitySnapshotProvider {
        BlockEntitySnapshot snapshot(org.bukkit.block.Block block);

        /** Default true preserves behavior for existing/test providers. */
        default boolean supports(Material material) { return true; }
    }

    private final Plugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final ChunkToucher chunkToucher;
    private final BlockEntitySnapshotProvider blockEntitySnapshotProvider;
    private final ChunkPipelineTimings stageTimings;
    private final ChunkPipelineTimings nativePrepareTimings;
    private final ChunkPipelineTimings nativeAssemblyTimings;
    private final Object cacheMutationLock = new Object();
    private final AtomicLong cacheEpoch = new AtomicLong();

    private final Map<Long, CachedChunkSnapshot> snapshotCache = new ConcurrentHashMap<>();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();
    private final AtomicLong dirtyInvalidations = new AtomicLong();
    private final AtomicLong uncachedBuildCount = new AtomicLong();
    private final AtomicLong uncachedBuildNanos = new AtomicLong();
    private final AtomicLong totalSkippedLayers = new AtomicLong();
    private final AtomicLong totalProbedBlocks = new AtomicLong();

    public PaperChunkSnapshotService(
            Plugin plugin,
            Supplier<PaperNodeConfig> configSupplier,
            Supplier<World> worldSupplier,
            ChunkToucher chunkToucher,
            BlockEntitySnapshotProvider blockEntitySnapshotProvider) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.chunkToucher = chunkToucher;
        this.blockEntitySnapshotProvider = blockEntitySnapshotProvider;
        PaperNodeConfig initialConfig = configSupplier.get();
        this.stageTimings = new ChunkPipelineTimings(initialConfig.chunkPipelineTimingsEnabled,
                "paper-capture", initialConfig.shardId, plugin.getLogger()::info,
                "Acquire", "SectionCopy", "BlockScan", "Biomes", "Total");
        this.nativePrepareTimings = new ChunkPipelineTimings(initialConfig.chunkPipelineTimingsEnabled,
                "paper-native-prepare", initialConfig.shardId, plugin.getLogger()::info,
                "Acquire", "SectionCopy", "TileEntities", "Biomes", "Total");
        this.nativeAssemblyTimings = new ChunkPipelineTimings(initialConfig.chunkPipelineTimingsEnabled,
                "paper-native-assemble", initialConfig.shardId, plugin.getLogger()::info,
                "BlockScan", "Total");
    }

    public ChunkSnapshot makeChunkSnapshot(int chunkX, int chunkZ) {
        PaperNodeConfig config = config();
        long packed = new ChunkKey(chunkX, chunkZ).packed();
        long now = System.currentTimeMillis();
        if (config.chunkSnapshotCacheEnabled) {
            CachedChunkSnapshot cached = snapshotCache.get(packed);
            if (cached != null && now - cached.createdAtMillis() <= config.chunkSnapshotCacheTtlMillis) {
                cacheHits.incrementAndGet();
                return cached.snapshot();
            }
        }
        cacheMisses.incrementAndGet();
        ChunkSnapshot snapshot = buildChunkSnapshotUncached(chunkX, chunkZ);
        if (config.chunkSnapshotCacheEnabled) {
            putSnapshot(packed, snapshot, now);
        }
        return snapshot;
    }

    public void markDirty(int chunkX, int chunkZ) {
        long packed = new ChunkKey(chunkX, chunkZ).packed();
        synchronized (cacheMutationLock) {
            cacheEpoch.incrementAndGet();
            if (snapshotCache.remove(packed) != null) dirtyInvalidations.incrementAndGet();
        }
    }

    public void clear(String reason) {
        int size;
        synchronized (cacheMutationLock) {
            cacheEpoch.incrementAndGet();
            size = snapshotCache.size();
            snapshotCache.clear();
        }
        plugin.getLogger().info("Cleared " + size + " Paper chunk snapshot cache entries (" + reason + ")");
    }

    public int cacheEntries() {
        return snapshotCache.size();
    }

    public long cacheHits() {
        return cacheHits.get();
    }

    public long cacheMisses() {
        return cacheMisses.get();
    }

    public long dirtyInvalidations() {
        return dirtyInvalidations.get();
    }

    /**
     * Capture the immutable Paper snapshot, complete biome sampling and the
     * supported live block entities on Paper's synchronous server thread.
     * The ordinary terrain scan is intentionally deferred to a native encode
     * worker. No World/Chunk/Block reference escapes this method.
     */
    public PreparedNativeChunk prepareNativeChunk(int chunkX, int chunkZ) {
        PaperNodeConfig config = config();
        if (!config.chunkNativeAsyncAssemblyEnabled || !config.chunkSnapshotSkipEmptySections) {
            // Exact 0.2.6.6 synchronous section-aware behavior is restored
            // by chunkNativeAsyncAssemblyEnabled=false. The separate
            // skipEmptySections flag retains its original full-height mode.
            return PreparedNativeChunk.cached(makeChunkSnapshot(chunkX, chunkZ));
        }
        long started = nativePrepareTimings.enabled() ? System.nanoTime() : 0L;
        long packed = new ChunkKey(chunkX, chunkZ).packed();
        long createdAt = System.currentTimeMillis();
        long epoch;
        synchronized (cacheMutationLock) {
            epoch = cacheEpoch.get();
            if (config.chunkSnapshotCacheEnabled) {
                CachedChunkSnapshot cached = snapshotCache.get(packed);
                if (cached != null && createdAt - cached.createdAtMillis() <= config.chunkSnapshotCacheTtlMillis) {
                    cacheHits.incrementAndGet();
                    return PreparedNativeChunk.cached(cached.snapshot());
                }
            }
        }
        cacheMisses.incrementAndGet();
        World world = world();
        if (config.loadChunksOnDemand) world.loadChunk(chunkX, chunkZ, true);
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        chunkToucher.touch(chunkX, chunkZ, "native-chunk-snapshot");
        long acquiredAt = nativePrepareTimings.enabled() ? System.nanoTime() : 0L;
        int minY = config.effectiveSnapshotMinY(world);
        int maxY = config.effectiveSnapshotMaxYInclusive(world);
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;

        // Bukkit documents ChunkSnapshot as a static, thread-safe read-only
        // copy intended for processing on another thread. Capture it here.
        org.bukkit.ChunkSnapshot palette = chunk.getChunkSnapshot(false, false, false);
        long copiedAt = nativePrepareTimings.enabled() ? System.nanoTime() : 0L;
        List<BlockEntitySnapshot> blockEntities = new ArrayList<>();
        // Work on actual tile entities instead of scanning ~36K live blocks
        // just to locate the few supported signs/containers.
        for (org.bukkit.block.BlockState tile : chunk.getTileEntities(false)) {
            int lx = tile.getX() - baseX;
            int lz = tile.getZ() - baseZ;
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || tile.getY() < minY || tile.getY() > maxY) continue;
            org.bukkit.block.Block liveBlock = chunk.getBlock(lx, tile.getY(), lz);
            if (!blockEntitySnapshotProvider.supports(liveBlock.getType())) continue;
            BlockEntitySnapshot entity = blockEntitySnapshotProvider.snapshot(liveBlock);
            if (entity != null) blockEntities.add(entity);
        }
        long tilesAt = nativePrepareTimings.enabled() ? System.nanoTime() : 0L;
        List<ChunkBiome> biomes = new ArrayList<>();
        collectBiomeSamples(world, baseX, baseZ, minY, maxY, biomes);
        if (nativePrepareTimings.enabled()) {
            long end = System.nanoTime();
            nativePrepareTimings.record(acquiredAt - started, copiedAt - acquiredAt,
                    tilesAt - copiedAt, end - tilesAt, end - started);
        }
        return new PreparedNativeChunk(null, palette, config.shardId, config.dimension,
                chunkX, chunkZ, world.getMinHeight(), minY, maxY, packed, epoch, createdAt,
                List.copyOf(blockEntities), List.copyOf(biomes));
    }

    /**
     * Never call World, Chunk, Block or the live block-entity provider here.
     * Only immutable Bukkit ChunkSnapshot data and detached DTOs are used.
     */
    public ChunkSnapshot completeNativeChunk(PreparedNativeChunk prepared) {
        if (prepared.cachedSnapshot() != null) return prepared.cachedSnapshot();
        long started = nativeAssemblyTimings.enabled() ? System.nanoTime() : 0L;
        List<ChunkBlock> blocks = new ArrayList<>();
        org.bukkit.ChunkSnapshot palette = prepared.palette();
        List<ChunkSectionScanPlan.Span> spans = ChunkSectionScanPlan.nonEmpty(
                prepared.worldMinY(), prepared.minY(), prepared.maxY(),
                palette::isSectionEmpty);
        for (ChunkSectionScanPlan.Span span : spans) {
            for (int y = span.minY(); y <= span.maxYInclusive(); y++) {
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        Material material = palette.getBlockType(lx, y, lz);
                        if (!material.isAir()) {
                            blocks.add(new ChunkBlock((prepared.chunkX() << 4) + lx, y,
                                    (prepared.chunkZ() << 4) + lz,
                                    palette.getBlockData(lx, y, lz).getAsString(false)));
                        }
                    }
                }
            }
        }
        ChunkSnapshot snapshot = new ChunkSnapshot(prepared.shardId(), prepared.dimension(),
                prepared.chunkX(), prepared.chunkZ(), List.of(), blocks,
                prepared.blockEntities(), prepared.biomes());
        // Do not resurrect a stale capture after markDirty or clear has
        // invalidated it while the off-thread block scan was running.
        if (config().chunkSnapshotCacheEnabled) {
            synchronized (cacheMutationLock) {
                if (cacheEpoch.get() == prepared.epoch()) {
                    putSnapshotLocked(prepared.packed(), snapshot, prepared.createdAt());
                }
            }
        }
        if (nativeAssemblyTimings.enabled()) {
            long done = System.nanoTime();
            nativeAssemblyTimings.record(done - started, done - started);
        }
        return snapshot;
    }

    public record PreparedNativeChunk(
            ChunkSnapshot cachedSnapshot, org.bukkit.ChunkSnapshot palette,
            String shardId, String dimension, int chunkX, int chunkZ,
            int worldMinY, int minY, int maxY, long packed, long epoch,
            long createdAt, List<BlockEntitySnapshot> blockEntities, List<ChunkBiome> biomes) {
        static PreparedNativeChunk cached(ChunkSnapshot snapshot) {
            return new PreparedNativeChunk(snapshot, null, null, null,
                    0, 0, 0, 0, 0, 0L, 0L, 0L, List.of(), List.of());
        }
    }

    private ChunkSnapshot buildChunkSnapshotUncached(int chunkX, int chunkZ) {
        long totalStart = stageTimings.enabled() ? System.nanoTime() : 0L;
        PaperNodeConfig config = config();
        World world = world();
        if (config.loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        chunkToucher.touch(chunkX, chunkZ, "chunk-snapshot");
        long acquiredAt = stageTimings.enabled() ? System.nanoTime() : 0L;
        int minY = config.effectiveSnapshotMinY(world);
        int maxYInclusive = config.effectiveSnapshotMaxYInclusive(world);
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;
        List<ChunkBlock> blocks = new ArrayList<>();
        List<BlockEntitySnapshot> blockEntities = new ArrayList<>();
        List<ChunkBiome> biomes = new ArrayList<>();

        // Section metadata is read on Paper's sync runner. Bukkit's section
        // indices are relative to the world minimum Y (not signed block Y / 16).
        // The full original scan remains available via config for rollback.
        final long startedAtNanos = System.nanoTime();
        org.bukkit.ChunkSnapshot sectionSnapshot = config.chunkSnapshotSkipEmptySections
                ? chunk.getChunkSnapshot(false, false, false) : null;
        List<ChunkSectionScanPlan.Span> spans = sectionSnapshot == null
                ? ChunkSectionScanPlan.full(minY, maxYInclusive)
                : ChunkSectionScanPlan.nonEmpty(world.getMinHeight(), minY, maxYInclusive,
                        sectionSnapshot::isSectionEmpty);
        long sectionsReadyAt = stageTimings.enabled() ? System.nanoTime() : 0L;
        int scannedLayers = 0;
        for (ChunkSectionScanPlan.Span span : spans) {
            scannedLayers += span.blockLayers();
            for (int y = span.minY(); y <= span.maxYInclusive(); y++) {
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        // Snapshot palette lookup avoids allocating a Bukkit Block
                        // for every air cell. Non-air cells are read from live Paper
                        // state as before, preserving BlockData and block entities.
                        org.bukkit.block.Block block = sectionSnapshot == null
                                ? chunk.getBlock(lx, y, lz) : null;
                        Material material = sectionSnapshot == null
                                ? block.getType() : sectionSnapshot.getBlockType(lx, y, lz);
                        if (!material.isAir()) {
                            if (sectionSnapshot != null) {
                                // The immutable block-state palette already
                                // contains full states. Avoid live Chunk#getBlock
                                // and Block#getBlockData for ordinary terrain.
                                blocks.add(new ChunkBlock(baseX + lx, y, baseZ + lz,
                                        sectionSnapshot.getBlockData(lx, y, lz).getAsString(false)));
                                if (blockEntitySnapshotProvider.supports(material)) {
                                    block = chunk.getBlock(lx, y, lz);
                                    BlockEntitySnapshot blockEntity = blockEntitySnapshotProvider.snapshot(block);
                                    if (blockEntity != null) blockEntities.add(blockEntity);
                                }
                            } else {
                                // Rollback/legacy mode: retain the exact live
                                // block and block-entity path from 0.2.6.4.
                                blocks.add(new ChunkBlock(baseX + lx, y, baseZ + lz, blockDataKey(block)));
                                BlockEntitySnapshot blockEntity = blockEntitySnapshotProvider.snapshot(block);
                                if (blockEntity != null) blockEntities.add(blockEntity);
                            }
                        }
                    }
                }
            }
        }
        long blocksReadyAt = stageTimings.enabled() ? System.nanoTime() : 0L;
        // Biomes are not block sections; keep every sample, including sky/cave
        // sections which contained no solid blocks.
        collectBiomeSamples(world, baseX, baseZ, minY, maxYInclusive, biomes);
        if (stageTimings.enabled()) {
            long doneAt = System.nanoTime();
            // Pure Paper sync-thread wall time; cache hits do not reach this path.
            stageTimings.record(acquiredAt - totalStart, sectionsReadyAt - acquiredAt,
                    blocksReadyAt - sectionsReadyAt, doneAt - blocksReadyAt, doneAt - totalStart);
        }
        long elapsedNanos = System.nanoTime() - startedAtNanos;
        long built = uncachedBuildCount.incrementAndGet();
        long nanosTotal = uncachedBuildNanos.addAndGet(elapsedNanos);
        long skippedLayersTotal = totalSkippedLayers.addAndGet(
                Math.max(0, maxYInclusive - minY + 1 - scannedLayers));
        long probesTotal = totalProbedBlocks.addAndGet(scannedLayers * 256L);
        if (built % 128L == 0L) {
            plugin.getLogger().info("snapshot scan shard=" + config.shardId
                    + " mode=" + (sectionSnapshot == null ? "legacy" : "section-aware")
                    + " built=" + built
                    + " avgCaptureMs=" + String.format(java.util.Locale.ROOT, "%.2f",
                            (double) nanosTotal / (double) built / 1_000_000D)
                    + " avgSkippedYLayers=" + (skippedLayersTotal / built)
                    + " avgProbedBlocks=" + (probesTotal / built)
                    + " cacheHits=" + cacheHits.get() + " cacheMisses=" + cacheMisses.get());
        }
        return new ChunkSnapshot(config.shardId, config.dimension, chunkX, chunkZ,
                List.of(), blocks, blockEntities, biomes);
    }


    private void collectBiomeSamples(World world, int baseX, int baseZ, int minY, int maxYInclusive, List<ChunkBiome> biomes) {
        int sampleMinY = alignDown(minY, 4);
        int sampleMaxY = alignDown(maxYInclusive, 4);
        for (int y = sampleMinY; y <= sampleMaxY; y += 4) {
            int sampleY = Math.max(world.getMinHeight(), Math.min(world.getMaxHeight() - 1, y + 2));
            for (int lx = 0; lx < 16; lx += 4) {
                int sampleX = baseX + lx + 2;
                for (int lz = 0; lz < 16; lz += 4) {
                    int sampleZ = baseZ + lz + 2;
                    biomes.add(new ChunkBiome(sampleX, sampleY, sampleZ, biomeKey(world, sampleX, sampleY, sampleZ)));
                }
            }
        }
    }

    private int alignDown(int value, int step) {
        return Math.floorDiv(value, step) * step;
    }

    private String biomeKey(World world, int x, int y, int z) {
        try {
            return world.getBiome(x, y, z).getKey().asString();
        } catch (Throwable ignored) {
            return "minecraft:plains";
        }
    }

    private void putSnapshot(long packed, ChunkSnapshot snapshot, long now) {
        synchronized (cacheMutationLock) {
            putSnapshotLocked(packed, snapshot, now);
        }
    }

    private void putSnapshotLocked(long packed, ChunkSnapshot snapshot, long now) {
        PaperNodeConfig config = config();
        if (snapshotCache.size() >= config.chunkSnapshotCacheMaxEntries && !snapshotCache.containsKey(packed)) {
            evictOne();
        }
        snapshotCache.put(packed, new CachedChunkSnapshot(snapshot, now));
    }

    private void evictOne() {
        snapshotCache.entrySet().stream()
                .min(Comparator.comparingLong(entry -> entry.getValue().createdAtMillis()))
                .map(Map.Entry::getKey)
                .ifPresent(snapshotCache::remove);
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private static String blockDataKey(org.bukkit.block.Block block) {
        return block.getBlockData().getAsString(false);
    }

    private record CachedChunkSnapshot(ChunkSnapshot snapshot, long createdAtMillis) {
    }
}

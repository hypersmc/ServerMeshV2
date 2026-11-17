package com.servermesh.paper.chunk;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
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

    @FunctionalInterface
    public interface BlockEntitySnapshotProvider {
        BlockEntitySnapshot snapshot(org.bukkit.block.Block block);
    }

    private final Plugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final ChunkToucher chunkToucher;
    private final BlockEntitySnapshotProvider blockEntitySnapshotProvider;

    private final Map<Long, CachedChunkSnapshot> snapshotCache = new ConcurrentHashMap<>();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();
    private final AtomicLong dirtyInvalidations = new AtomicLong();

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
        if (snapshotCache.remove(packed) != null) {
            dirtyInvalidations.incrementAndGet();
        }
    }

    public void clear(String reason) {
        int size = snapshotCache.size();
        snapshotCache.clear();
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

    private ChunkSnapshot buildChunkSnapshotUncached(int chunkX, int chunkZ) {
        PaperNodeConfig config = config();
        World world = world();
        if (config.loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        chunkToucher.touch(chunkX, chunkZ, "chunk-snapshot");
        int minY = config.effectiveSnapshotMinY(world);
        int maxYInclusive = config.effectiveSnapshotMaxYInclusive(world);
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;
        List<ChunkBlock> blocks = new ArrayList<>();
        List<BlockEntitySnapshot> blockEntities = new ArrayList<>();
        List<ChunkBiome> biomes = new ArrayList<>();

        for (int y = minY; y <= maxYInclusive; y++) {
            for (int lx = 0; lx < 16; lx++) {
                for (int lz = 0; lz < 16; lz++) {
                    org.bukkit.block.Block block = chunk.getBlock(lx, y, lz);
                    Material material = block.getType();
                    if (!material.isAir()) {
                        blocks.add(new ChunkBlock(baseX + lx, y, baseZ + lz, blockDataKey(block)));
                        BlockEntitySnapshot blockEntity = blockEntitySnapshotProvider.snapshot(block);
                        if (blockEntity != null) {
                            blockEntities.add(blockEntity);
                        }
                    }
                }
            }
        }
        collectBiomeSamples(world, baseX, baseZ, minY, maxYInclusive, biomes);
        return new ChunkSnapshot(config.shardId, config.dimension, chunkX, chunkZ, List.of(), blocks, blockEntities, biomes);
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

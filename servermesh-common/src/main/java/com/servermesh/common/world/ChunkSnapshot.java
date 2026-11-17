package com.servermesh.common.world;

import com.servermesh.common.blockentity.BlockEntitySnapshot;

import java.util.List;

/**
 * Minimal semantic chunk payload.
 * V2 intentionally streams semantic world state from shards, not raw Minecraft packets.
 *
 * The dimension field is part of the identity. The gateway must not cache or apply chunks
 * from minecraft:overworld, minecraft:the_nether and minecraft:the_end under the same x/z key.
 */
public record ChunkSnapshot(
        String shardId,
        String dimension,
        int chunkX,
        int chunkZ,
        List<BlockLayer> layers,
        List<ChunkBlock> blocks,
        List<BlockEntitySnapshot> blockEntities,
        List<ChunkBiome> biomes
) {
    public ChunkSnapshot(String shardId, int chunkX, int chunkZ, List<BlockLayer> layers) {
        this(shardId, MeshDimension.OVERWORLD, chunkX, chunkZ, layers, List.of(), List.of(), List.of());
    }

    public ChunkSnapshot(String shardId, int chunkX, int chunkZ, List<BlockLayer> layers, List<ChunkBlock> blocks) {
        this(shardId, MeshDimension.OVERWORLD, chunkX, chunkZ, layers, blocks, List.of(), List.of());
    }

    public ChunkSnapshot(String shardId, int chunkX, int chunkZ, List<BlockLayer> layers, List<ChunkBlock> blocks, List<BlockEntitySnapshot> blockEntities) {
        this(shardId, MeshDimension.OVERWORLD, chunkX, chunkZ, layers, blocks, blockEntities, List.of());
    }

    public ChunkSnapshot(String shardId, String dimension, int chunkX, int chunkZ, List<BlockLayer> layers) {
        this(shardId, dimension, chunkX, chunkZ, layers, List.of(), List.of(), List.of());
    }

    public ChunkSnapshot(String shardId, String dimension, int chunkX, int chunkZ, List<BlockLayer> layers, List<ChunkBlock> blocks) {
        this(shardId, dimension, chunkX, chunkZ, layers, blocks, List.of(), List.of());
    }


    public ChunkSnapshot(String shardId, String dimension, int chunkX, int chunkZ, List<BlockLayer> layers, List<ChunkBlock> blocks, List<BlockEntitySnapshot> blockEntities) {
        this(shardId, dimension, chunkX, chunkZ, layers, blocks, blockEntities, List.of());
    }

    public ChunkSnapshot {
        dimension = MeshDimension.normalize(dimension);
        layers = layers == null ? List.of() : List.copyOf(layers);
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        blockEntities = blockEntities == null ? List.of() : List.copyOf(blockEntities);
        biomes = biomes == null ? List.of() : List.copyOf(biomes);
    }
}

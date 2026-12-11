package com.servermesh.paper.chunk;

import com.servermesh.common.world.ChunkBlock;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.List;

/**
 * No live Bukkit world access: the immutable ChunkSnapshot is explicitly
 * documented for handoff to another thread after synchronous capture.
 */
final class NativeSnapshotBlockScanner {
    private NativeSnapshotBlockScanner() { }

    static List<ChunkBlock> scan(ChunkSnapshot palette, int chunkX, int chunkZ,
                                  int worldMinY, int minY, int maxY) {
        List<ChunkBlock> blocks = new ArrayList<>();
        List<ChunkSectionScanPlan.Span> spans =
                ChunkSectionScanPlan.nonEmpty(worldMinY, minY, maxY, palette::isSectionEmpty);
        int xBase = chunkX << 4;
        int zBase = chunkZ << 4;
        for (ChunkSectionScanPlan.Span span : spans) {
            for (int y = span.minY(); y <= span.maxYInclusive(); y++) {
                for (int lx = 0; lx < 16; lx++) {
                    for (int lz = 0; lz < 16; lz++) {
                        Material material = palette.getBlockType(lx, y, lz);
                        if (material != Material.AIR && material != Material.CAVE_AIR
                                && material != Material.VOID_AIR) {
                            blocks.add(new ChunkBlock(xBase + lx, y, zBase + lz,
                                    palette.getBlockData(lx, y, lz).getAsString(false)));
                        }
                    }
                }
            }
        }
        return blocks;
    }
}

package com.servermesh.paper.chunk;

import com.servermesh.common.world.ChunkBlock;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NativeSnapshotBlockScannerTest {
    @Test
    void scansOnlyNonEmptySectionsAndKeepsNegativeAbsoluteCoordinates() {
        AtomicInteger probed = new AtomicInteger();
        AtomicInteger blockDataAccesses = new AtomicInteger();
        ChunkSnapshot palette = palette(probed, blockDataAccesses);
        List<ChunkBlock> blocks = NativeSnapshotBlockScanner.scan(
                palette, -3, 5, -64, -64, -33);
        assertEquals(List.of(
                new ChunkBlock(-47, -63, 82, "minecraft:stone"),
                new ChunkBlock(-45, -62, 84, "minecraft:oak_stairs[facing=east]")
        ), blocks);
        assertEquals(16 * 16 * 16, probed.get(), "Upper all-air section must not be probed");
        assertEquals(2, blockDataAccesses.get(), "Only two non-air blocks need block data");
    }

    @Test
    void customBoundsClipSectionsWithoutScanningBelowMinimumY() {
        AtomicInteger probed = new AtomicInteger();
        ChunkSnapshot palette = palette(probed, new AtomicInteger());
        List<ChunkBlock> blocks = NativeSnapshotBlockScanner.scan(
                palette, -3, 5, -64, -62, -62);
        assertEquals(1, blocks.size());
        assertEquals(-62, blocks.getFirst().y());
        assertEquals(16 * 16, probed.get());
    }

    private static ChunkSnapshot palette(AtomicInteger blockProbes, AtomicInteger blockDataAccesses) {
        return (ChunkSnapshot) Proxy.newProxyInstance(
                ChunkSnapshot.class.getClassLoader(), new Class<?>[]{ChunkSnapshot.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isSectionEmpty" -> ((Integer) args[0]) != 0;
                    case "getBlockType" -> {
                        blockProbes.incrementAndGet();
                        int x = (Integer) args[0], y = (Integer) args[1], z = (Integer) args[2];
                        if (x == 1 && y == -63 && z == 2) yield Material.STONE;
                        if (x == 3 && y == -62 && z == 4) yield Material.OAK_STAIRS;
                        yield Material.AIR;
                    }
                    case "getBlockData" -> {
                        blockDataAccesses.incrementAndGet();
                        int x = (Integer) args[0];
                        yield blockData(x == 1 ? "minecraft:stone" :
                                "minecraft:oak_stairs[facing=east]");
                    }
                    case "toString" -> "TestChunkSnapshot";
                    default -> throw new AssertionError("Live/non-snapshot method used: " + method.getName());
                });
    }

    private static BlockData blockData(String blockState) {
        return (BlockData) Proxy.newProxyInstance(
                BlockData.class.getClassLoader(), new Class<?>[]{BlockData.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getAsString")) return blockState;
                    throw new AssertionError("Unexpected BlockData method " + method.getName());
                });
    }
}

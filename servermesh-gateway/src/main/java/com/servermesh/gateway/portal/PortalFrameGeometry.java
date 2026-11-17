package com.servermesh.gateway.portal;

import net.minestom.server.instance.block.Block;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

/**
 * Shared gateway-side geometry for vanilla nether portal apertures.
 *
 * ServerMesh needs the same portal rectangle/side interpretation for preview and
 * transfer. If the preview guesses one rectangle while transfer guesses another,
 * target sampling appears offset and the fake view can leak around the frame.
 * This helper only describes the connected minecraft:nether_portal aperture; it
 * does not mutate Paper or gateway world state.
 */
public final class PortalFrameGeometry {
    private PortalFrameGeometry() {
    }

    @FunctionalInterface
    public interface BlockLookup {
        Block blockAt(int x, int y, int z);
    }

    public enum Axis {
        X("x"),
        Z("z");

        private final String key;

        Axis(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static Axis fromKey(String key) {
            return "z".equalsIgnoreCase(key) ? Z : X;
        }
    }

    public enum Normal {
        POSITIVE_X(1, 0),
        NEGATIVE_X(-1, 0),
        POSITIVE_Z(0, 1),
        NEGATIVE_Z(0, -1);

        private final int dx;
        private final int dz;

        Normal(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        public int dx() {
            return dx;
        }

        public int dz() {
            return dz;
        }
    }

    public record BlockPos(int x, int y, int z) {}

    public record Frame(Axis axis,
                        List<BlockPos> apertureBlocks,
                        int minY,
                        int maxY,
                        int minLateral,
                        int maxLateral,
                        int centerX,
                        int centerZ) {
        public Frame {
            Objects.requireNonNull(axis, "axis");
            apertureBlocks = List.copyOf(apertureBlocks == null ? List.of() : apertureBlocks);
        }

        public int height() {
            return Math.max(1, maxY - minY + 1);
        }

        public String axisKey() {
            return axis.key();
        }

        public String key() {
            return axis + ":" + minY + ":" + maxY + ":" + minLateral + ":" + maxLateral + ":" + centerX + ":" + centerZ;
        }

        public double planeCoordinate() {
            return axis == Axis.X ? centerZ + 0.5D : centerX + 0.5D;
        }

        public Normal normalBehind(double x, double z) {
            if (axis == Axis.X) {
                return z >= centerZ + 0.5D ? Normal.NEGATIVE_Z : Normal.POSITIVE_Z;
            }
            return x >= centerX + 0.5D ? Normal.NEGATIVE_X : Normal.POSITIVE_X;
        }
    }

    public static Frame collectNetherPortalFrame(int seedX, int seedY, int seedZ, Axis seedAxis, BlockLookup lookup) {
        Objects.requireNonNull(seedAxis, "seedAxis");
        Objects.requireNonNull(lookup, "lookup");

        Set<BlockPos> visited = new HashSet<>();
        Queue<BlockPos> queue = new ArrayDeque<>();
        BlockPos start = new BlockPos(seedX, seedY, seedZ);
        visited.add(start);
        queue.add(start);

        int lateralDx = seedAxis == Axis.X ? 1 : 0;
        int lateralDz = seedAxis == Axis.Z ? 1 : 0;
        while (!queue.isEmpty() && visited.size() < 128) {
            BlockPos pos = queue.poll();
            BlockPos[] neighbours = new BlockPos[] {
                    new BlockPos(pos.x(), pos.y() + 1, pos.z()),
                    new BlockPos(pos.x(), pos.y() - 1, pos.z()),
                    new BlockPos(pos.x() + lateralDx, pos.y(), pos.z() + lateralDz),
                    new BlockPos(pos.x() - lateralDx, pos.y(), pos.z() - lateralDz)
            };
            for (BlockPos next : neighbours) {
                if (visited.contains(next)) {
                    continue;
                }
                Block block = lookup.blockAt(next.x(), next.y(), next.z());
                if (isNetherPortal(block) && axisFromBlock(block) == seedAxis) {
                    visited.add(next);
                    queue.add(next);
                }
            }
        }

        List<BlockPos> positions = visited.stream()
                .sorted(Comparator.comparingInt(BlockPos::y)
                        .thenComparingInt(BlockPos::x)
                        .thenComparingInt(BlockPos::z))
                .toList();
        int minY = positions.stream().mapToInt(BlockPos::y).min().orElse(seedY);
        int maxY = positions.stream().mapToInt(BlockPos::y).max().orElse(seedY);
        int minLateral = positions.stream().mapToInt(pos -> seedAxis == Axis.X ? pos.x() : pos.z()).min().orElse(seedAxis == Axis.X ? seedX : seedZ);
        int maxLateral = positions.stream().mapToInt(pos -> seedAxis == Axis.X ? pos.x() : pos.z()).max().orElse(seedAxis == Axis.X ? seedX : seedZ);
        int centerX = seedAxis == Axis.X ? Math.floorDiv(minLateral + maxLateral, 2) : seedX;
        int centerZ = seedAxis == Axis.Z ? Math.floorDiv(minLateral + maxLateral, 2) : seedZ;
        return new Frame(seedAxis, positions, minY, maxY, minLateral, maxLateral, centerX, centerZ);
    }

    public static boolean isNetherPortal(Block block) {
        return block != null && block.key() != null && "minecraft:nether_portal".equals(block.key().asString());
    }

    public static Axis axisFromBlock(Block block) {
        String state = block == null ? "" : block.state().toLowerCase(Locale.ROOT);
        return state.contains("axis=z") ? Axis.Z : Axis.X;
    }
}

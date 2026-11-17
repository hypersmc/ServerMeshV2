package com.servermesh.common.world;

/** Dimension coordinate conversion rules used by Nether/End portal routing. */
public final class PortalCoordinateMapper {
    private PortalCoordinateMapper() {
    }

    public static double mapX(String sourceDimension, String targetDimension, double x) {
        return mapHorizontal(sourceDimension, targetDimension, x);
    }

    public static double mapZ(String sourceDimension, String targetDimension, double z) {
        return mapHorizontal(sourceDimension, targetDimension, z);
    }

    public static int mapBlockX(String sourceDimension, String targetDimension, int x) {
        return (int) Math.floor(mapX(sourceDimension, targetDimension, x));
    }

    public static int mapBlockZ(String sourceDimension, String targetDimension, int z) {
        return (int) Math.floor(mapZ(sourceDimension, targetDimension, z));
    }

    private static double mapHorizontal(String sourceDimension, String targetDimension, double value) {
        String source = MeshDimension.normalize(sourceDimension);
        String target = MeshDimension.normalize(targetDimension);
        if (MeshDimension.OVERWORLD.equals(source) && MeshDimension.NETHER.equals(target)) {
            return value / 8.0D;
        }
        if (MeshDimension.NETHER.equals(source) && MeshDimension.OVERWORLD.equals(target)) {
            return value * 8.0D;
        }
        return value;
    }
}

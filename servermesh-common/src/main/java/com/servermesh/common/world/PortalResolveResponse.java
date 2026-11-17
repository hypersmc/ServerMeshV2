package com.servermesh.common.world;

/** Paper-authoritative result for a pending dimension transfer or portal preview resolve. */
public record PortalResolveResponse(
        boolean ok,
        String message,
        String dimension,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean foundPortal,
        boolean createdPortal,
        boolean hasPortalSurface,
        String portalAxis,
        int portalMinY,
        int portalMaxY,
        int portalMinLateral,
        int portalMaxLateral,
        int portalCenterX,
        int portalCenterZ,
        int portalNormalX,
        int portalNormalZ
) {
    public PortalResolveResponse {
        dimension = MeshDimension.normalize(dimension);
        message = message == null ? "" : message;
        portalAxis = portalAxis == null ? "" : portalAxis.toLowerCase();
        portalNormalX = clampNormal(portalNormalX);
        portalNormalZ = clampNormal(portalNormalZ);
        if (portalNormalX != 0 && portalNormalZ != 0) {
            portalNormalZ = 0;
        }
    }

    public static PortalResolveResponse ok(String dimension,
                                           double x,
                                           double y,
                                           double z,
                                           float yaw,
                                           float pitch,
                                           boolean foundPortal,
                                           boolean createdPortal,
                                           String message) {
        return new PortalResolveResponse(true, message, dimension, x, y, z, yaw, pitch, foundPortal, createdPortal,
                false, "", 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public static PortalResolveResponse okWithPortal(String dimension,
                                                     double x,
                                                     double y,
                                                     double z,
                                                     float yaw,
                                                     float pitch,
                                                     boolean foundPortal,
                                                     boolean createdPortal,
                                                     String message,
                                                     String portalAxis,
                                                     int portalMinY,
                                                     int portalMaxY,
                                                     int portalMinLateral,
                                                     int portalMaxLateral,
                                                     int portalCenterX,
                                                     int portalCenterZ) {
        return okWithPortal(dimension, x, y, z, yaw, pitch, foundPortal, createdPortal, message,
                portalAxis, portalMinY, portalMaxY, portalMinLateral, portalMaxLateral, portalCenterX, portalCenterZ, 0, 0);
    }

    public static PortalResolveResponse okWithPortal(String dimension,
                                                     double x,
                                                     double y,
                                                     double z,
                                                     float yaw,
                                                     float pitch,
                                                     boolean foundPortal,
                                                     boolean createdPortal,
                                                     String message,
                                                     String portalAxis,
                                                     int portalMinY,
                                                     int portalMaxY,
                                                     int portalMinLateral,
                                                     int portalMaxLateral,
                                                     int portalCenterX,
                                                     int portalCenterZ,
                                                     int portalNormalX,
                                                     int portalNormalZ) {
        return new PortalResolveResponse(true, message, dimension, x, y, z, yaw, pitch, foundPortal, createdPortal,
                true, portalAxis, portalMinY, portalMaxY, portalMinLateral, portalMaxLateral, portalCenterX, portalCenterZ,
                portalNormalX, portalNormalZ);
    }

    public static PortalResolveResponse fail(String dimension, String message) {
        return new PortalResolveResponse(false, message, dimension, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, false, false,
                false, "", 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static int clampNormal(int value) {
        return Integer.compare(value, 0);
    }
}

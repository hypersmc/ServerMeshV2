package com.servermesh.common.world;

/**
 * Gateway -> node request asking the authoritative target-dimension Paper shard to
 * validate or adjust a portal transfer destination.
 *
 * The gateway still owns mesh routing and the vanilla client connection. The Paper
 * node owns real-world target chunk loading, portal search/creation policy and safe
 * landing selection for the world it serves.
 */
public record PortalResolveRequest(
        String sourceDimension,
        String targetDimension,
        String portalType,
        double requestedX,
        double requestedY,
        double requestedZ,
        float yaw,
        float pitch,
        boolean allowCreate,
        int sourcePortalNormalX,
        int sourcePortalNormalZ,
        String sourcePortalAxis
) {
    public PortalResolveRequest {
        sourceDimension = MeshDimension.normalize(sourceDimension);
        targetDimension = MeshDimension.normalize(targetDimension);
        portalType = portalType == null || portalType.isBlank() ? "nether" : portalType;
        sourcePortalNormalX = clampNormal(sourcePortalNormalX);
        sourcePortalNormalZ = clampNormal(sourcePortalNormalZ);
        if (sourcePortalNormalX != 0 && sourcePortalNormalZ != 0) {
            sourcePortalNormalZ = 0;
        }
        sourcePortalAxis = normalizeAxis(sourcePortalAxis, sourcePortalNormalX, sourcePortalNormalZ);
    }


    public PortalResolveRequest(String sourceDimension,
                                String targetDimension,
                                String portalType,
                                double requestedX,
                                double requestedY,
                                double requestedZ,
                                float yaw,
                                float pitch,
                                boolean allowCreate,
                                int sourcePortalNormalX,
                                int sourcePortalNormalZ) {
        this(sourceDimension, targetDimension, portalType, requestedX, requestedY, requestedZ, yaw, pitch, allowCreate,
                sourcePortalNormalX, sourcePortalNormalZ, "");
    }

    /**
     * Compatibility constructor for preview/legacy callers without explicit side.
     */
    public PortalResolveRequest(String sourceDimension,
                                String targetDimension,
                                String portalType,
                                double requestedX,
                                double requestedY,
                                double requestedZ,
                                float yaw,
                                float pitch,
                                boolean allowCreate) {
        this(sourceDimension, targetDimension, portalType, requestedX, requestedY, requestedZ, yaw, pitch, allowCreate, 0, 0, "");
    }

    /**
     * Compatibility constructor for real transfers. Transfers may create a destination
     * portal when the target Paper node is configured to do so.
     */
    public PortalResolveRequest(String sourceDimension,
                                String targetDimension,
                                String portalType,
                                double requestedX,
                                double requestedY,
                                double requestedZ,
                                float yaw,
                                float pitch) {
        this(sourceDimension, targetDimension, portalType, requestedX, requestedY, requestedZ, yaw, pitch, true, 0, 0, "");
    }

    private static String normalizeAxis(String axis, int normalX, int normalZ) {
        if (axis != null) {
            String normalized = axis.trim().toLowerCase();
            if ("x".equals(normalized) || "z".equals(normalized)) {
                return normalized;
            }
        }
        if (normalX != 0) {
            return "z";
        }
        if (normalZ != 0) {
            return "x";
        }
        return "";
    }

    private static int clampNormal(int value) {
        return Integer.compare(value, 0);
    }
}

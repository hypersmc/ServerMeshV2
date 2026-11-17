package com.servermesh.common.player;

/** Response from an authoritative shard after mutating player state. */
public record PlayerDamageResponse(
        boolean ok,
        String message,
        MeshPlayerSnapshot snapshot,
        boolean killed,
        boolean damaged,
        double knockbackX,
        double knockbackY,
        double knockbackZ,
        long invulnerabilityMillisRemaining
) {
    public static PlayerDamageResponse ok(String message, MeshPlayerSnapshot snapshot, boolean killed) {
        return new PlayerDamageResponse(true, message, snapshot, killed, true, 0.0D, 0.0D, 0.0D, 0L);
    }

    public static PlayerDamageResponse ok(String message,
                                          MeshPlayerSnapshot snapshot,
                                          boolean killed,
                                          boolean damaged,
                                          double knockbackX,
                                          double knockbackY,
                                          double knockbackZ,
                                          long invulnerabilityMillisRemaining) {
        return new PlayerDamageResponse(true, message, snapshot, killed, damaged,
                knockbackX, knockbackY, knockbackZ, invulnerabilityMillisRemaining);
    }

    public static PlayerDamageResponse fail(String message) {
        return new PlayerDamageResponse(false, message, null, false, false, 0.0D, 0.0D, 0.0D, 0L);
    }
}
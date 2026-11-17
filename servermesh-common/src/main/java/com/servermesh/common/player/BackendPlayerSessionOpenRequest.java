package com.servermesh.common.player;

import java.util.UUID;

/**
 * Requests a short-lived login ticket for one real backend Paper player session.
 *
 * The public Minecraft client remains connected to the gateway. The gateway uses
 * the returned synthetic login name only on the private Paper backend port; the
 * Paper adapter replaces that synthetic profile with the real UUID/name during
 * AsyncPlayerPreLoginEvent.
 *
 * A standby request is admitted from Paper's prepared-player state before the
 * target shard becomes authoritative. Standby players are real CraftPlayers, but
 * they do not mirror state into the target authority record or receive commands
 * and movement until the gateway explicitly activates the session after handoff.
 */
public record BackendPlayerSessionOpenRequest(
        UUID playerId,
        String sessionId,
        PlayerSnapshot snapshot,
        String textureValue,
        String textureSignature,
        long requestedAtMillis,
        boolean standby,
        PlayerInventorySnapshot inventory,
        PlayerLifecycleSnapshot lifecycleState
) {
    public BackendPlayerSessionOpenRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
        textureValue = textureValue == null ? "" : textureValue;
        textureSignature = textureSignature == null ? "" : textureSignature;
    }

    /** Backward-compatible constructor for a session without v0.2.5.1 lifecycle transfer. */
    public BackendPlayerSessionOpenRequest(UUID playerId,
                                           String sessionId,
                                           PlayerSnapshot snapshot,
                                           String textureValue,
                                           String textureSignature,
                                           long requestedAtMillis,
                                           boolean standby,
                                           PlayerInventorySnapshot inventory) {
        this(playerId, sessionId, snapshot, textureValue, textureSignature,
                requestedAtMillis, standby, inventory, null);
    }

    /** Backward-compatible constructor for a session without inventory/state transfer. */
    public BackendPlayerSessionOpenRequest(UUID playerId,
                                           String sessionId,
                                           PlayerSnapshot snapshot,
                                           String textureValue,
                                           String textureSignature,
                                           long requestedAtMillis,
                                           boolean standby) {
        this(playerId, sessionId, snapshot, textureValue, textureSignature,
                requestedAtMillis, standby, null, null);
    }

    /** Backward-compatible constructor for an immediately active backend session. */
    public BackendPlayerSessionOpenRequest(UUID playerId,
                                           String sessionId,
                                           PlayerSnapshot snapshot,
                                           String textureValue,
                                           String textureSignature,
                                           long requestedAtMillis) {
        this(playerId, sessionId, snapshot, textureValue, textureSignature,
                requestedAtMillis, false, null, null);
    }
}

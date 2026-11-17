package com.servermesh.common.player;

import java.util.UUID;

/** Promotes an already connected standby CraftPlayer into the active backend authority session. */
public record BackendPlayerSessionActivateRequest(
        UUID playerId,
        String sessionId,
        PlayerSnapshot snapshot,
        PlayerInventorySnapshot inventory,
        PlayerLifecycleSnapshot lifecycleState,
        long requestedAtMillis
) {
    public BackendPlayerSessionActivateRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
    }

    /** Backward-compatible constructor for activation without v0.2.5.1 lifecycle transfer. */
    public BackendPlayerSessionActivateRequest(UUID playerId,
                                               String sessionId,
                                               PlayerSnapshot snapshot,
                                               PlayerInventorySnapshot inventory,
                                               long requestedAtMillis) {
        this(playerId, sessionId, snapshot, inventory, null, requestedAtMillis);
    }

    /** Backward-compatible constructor for activation without inventory/state transfer. */
    public BackendPlayerSessionActivateRequest(UUID playerId,
                                               String sessionId,
                                               PlayerSnapshot snapshot,
                                               long requestedAtMillis) {
        this(playerId, sessionId, snapshot, null, null, requestedAtMillis);
    }
}

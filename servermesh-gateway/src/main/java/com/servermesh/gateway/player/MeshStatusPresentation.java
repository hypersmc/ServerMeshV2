package com.servermesh.gateway.player;

/** Pure title lifecycle: debounce brief transfers, refresh holds, and clear once. */
final class MeshStatusPresentation {
    enum Decision { NONE, SHOW, READY, CLEAR }
    private static final long TRANSFER_GRACE = 400L;
    private static final long REFRESH = 1000L;
    private PlayerMeshStatus.Status candidate;
    private PlayerMeshStatus.Status shown;
    private boolean shownBoundary;
    private long candidateSince;
    private long lastShown;

    Decision update(PlayerMeshStatus.Status status, boolean boundaryOnly, boolean ready, long now) {
        if (status == null) {
            candidate = null;
            if (shown == null) return Decision.NONE;
            boolean recovered = ready && !shownBoundary;
            shown = null;
            shownBoundary = false;
            return recovered ? Decision.READY : Decision.CLEAR;
        }
        if (!status.equals(candidate)) {
            candidate = status;
            candidateSince = now;
        }
        if (shown == null && !status.immediate() && now - candidateSince < TRANSFER_GRACE) return Decision.NONE;
        if (!status.equals(shown) || shownBoundary != boundaryOnly || now - lastShown >= REFRESH) {
            shown = status;
            shownBoundary = boundaryOnly;
            lastShown = now;
            return Decision.SHOW;
        }
        return Decision.NONE;
    }
}

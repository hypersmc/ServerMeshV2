package com.servermesh.gateway.inventory;

/** Result of a deterministic gateway-side item transfer. */
public record ItemMoveResult(int movedAmount) {
    public boolean movedAny() {
        return movedAmount > 0;
    }
}
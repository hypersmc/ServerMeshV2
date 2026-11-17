package com.servermesh.gateway.inventory;

/**
 * Top-container slot drop captured before Minestom mutates the open window.
 *
 * The router consumes this after the click so Paper can spawn the dropped item
 * with the same metadata the container snapshot carried.
 */
public record PendingInventoryDrop(
        int slot,
        String itemKey,
        int amountBefore,
        String displayName,
        String itemStackData,
        long createdAtMillis
) {
}
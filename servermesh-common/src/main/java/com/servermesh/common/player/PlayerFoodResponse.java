package com.servermesh.common.player;

/** Result of authoritative food consumption. */
public record PlayerFoodResponse(
        boolean ok,
        String message,
        MeshPlayerSnapshot snapshot,
        boolean consumeItem
) {
    public static PlayerFoodResponse ok(String message, MeshPlayerSnapshot snapshot, boolean consumeItem) {
        return new PlayerFoodResponse(true, message, snapshot, consumeItem);
    }

    public static PlayerFoodResponse fail(String message) {
        return new PlayerFoodResponse(false, message, null, false);
    }
}

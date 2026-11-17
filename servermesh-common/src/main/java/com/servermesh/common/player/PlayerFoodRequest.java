package com.servermesh.common.player;

import java.util.UUID;

/** Request to consume a food item against authoritative shard-side player state. */
public record PlayerFoodRequest(
        UUID playerId,
        long sequence,
        int nutrition,
        float saturationModifier,
        boolean canAlwaysEat,
        String itemKey
) {}

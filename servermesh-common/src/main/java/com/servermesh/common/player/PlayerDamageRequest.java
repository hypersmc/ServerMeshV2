package com.servermesh.common.player;

import java.util.UUID;

/** Request to apply gameplay damage to a player on that player's authoritative shard. */
public record PlayerDamageRequest(
        UUID attackerId,
        UUID targetId,
        long sequence,
        double damage,
        double attackerX,
        double attackerY,
        double attackerZ,
        String reason,
        double knockbackHorizontal,
        double knockbackVertical,
        long invulnerabilityMillis
) {}
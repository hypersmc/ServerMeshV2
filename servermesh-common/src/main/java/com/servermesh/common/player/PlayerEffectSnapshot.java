package com.servermesh.common.player;

/** One active Paper potion/status effect transferred with a backend player. */
public record PlayerEffectSnapshot(
        String effectKey,
        int amplifier,
        int durationTicks,
        boolean ambient,
        boolean particles,
        boolean icon
) {
    public PlayerEffectSnapshot {
        effectKey = effectKey == null ? "" : effectKey.trim();
        amplifier = Math.max(0, amplifier);
        durationTicks = Math.max(-1, durationTicks);
    }
}

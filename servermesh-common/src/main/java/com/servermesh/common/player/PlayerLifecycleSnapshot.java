package com.servermesh.common.player;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exact Paper-owned player state that must survive a prepared backend handoff.
 *
 * Position remains in {@link PlayerSnapshot}; this record carries gameplay and
 * lifecycle state that the gateway must not independently simulate while a real
 * CraftPlayer controls the session.
 */
public record PlayerLifecycleSnapshot(
        double health,
        double maxHealth,
        int food,
        float saturation,
        float exhaustion,
        double absorption,
        String gameMode,
        boolean allowFlying,
        boolean flying,
        int experienceLevel,
        float experienceProgress,
        int totalExperience,
        List<PlayerEffectSnapshot> effects,
        List<PlayerAttributeSnapshot> attributes,
        Map<String, Integer> cooldowns,
        int fireTicks,
        int remainingAir,
        int maximumAir,
        float fallDistance,
        int portalCooldown,
        int noDamageTicks,
        double velocityX,
        double velocityY,
        double velocityZ,
        PlayerRespawnLocationSnapshot respawnLocation,
        Map<String, Integer> statistics,
        boolean alive,
        long revision,
        long capturedAtMillis
) {
    public PlayerLifecycleSnapshot {
        maxHealth = finite(maxHealth, 20.0D);
        maxHealth = Math.max(1.0D, maxHealth);
        health = finite(health, maxHealth);
        health = Math.max(0.0D, Math.min(maxHealth, health));
        food = Math.max(0, Math.min(20, food));
        saturation = clamp(saturation, 0.0F, 20.0F);
        exhaustion = Math.max(0.0F, finite(exhaustion, 0.0F));
        absorption = Math.max(0.0D, finite(absorption, 0.0D));
        gameMode = gameMode == null || gameMode.isBlank() ? "survival" : gameMode.trim();
        experienceLevel = Math.max(0, experienceLevel);
        experienceProgress = clamp(experienceProgress, 0.0F, 1.0F);
        totalExperience = Math.max(0, totalExperience);
        effects = effects == null ? List.of() : List.copyOf(effects);
        attributes = attributes == null ? List.of() : List.copyOf(attributes);
        cooldowns = normalizedCounters(cooldowns);
        fireTicks = Math.max(0, fireTicks);
        remainingAir = Math.max(0, remainingAir);
        maximumAir = Math.max(0, maximumAir);
        fallDistance = Math.max(0.0F, finite(fallDistance, 0.0F));
        portalCooldown = Math.max(0, portalCooldown);
        noDamageTicks = Math.max(0, noDamageTicks);
        velocityX = finite(velocityX, 0.0D);
        velocityY = finite(velocityY, 0.0D);
        velocityZ = finite(velocityZ, 0.0D);
        statistics = normalizedCounters(statistics);
        revision = Math.max(0L, revision);
        capturedAtMillis = Math.max(0L, capturedAtMillis);
    }

    private static Map<String, Integer> normalizedCounters(Map<String, Integer> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, Integer> normalized = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (key == null || key.isBlank()) return;
            normalized.put(key.trim(), Math.max(0, value == null ? 0 : value));
        });
        return Map.copyOf(normalized);
    }

    private static double finite(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static float finite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}

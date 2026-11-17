package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.InventoryProperty;
import net.minestom.server.inventory.type.BeaconInventory;
import net.minestom.server.potion.PotionEffect;

import java.lang.reflect.Method;
import java.util.Locale;

/** ServerMesh beacon menu with access to vanilla property packets. */
public final class GatewayBeaconInventory extends BeaconInventory implements GatewayPropertyInventory {
    public GatewayBeaconInventory(String title) {
        super(title);
    }

    public void applyBeaconState(int powerLevel, String primaryKey, String secondaryKey, int primaryId, int secondaryId) {
        int normalizedPowerLevel = Math.max(0, powerLevel);
        int normalizedPrimaryId = normalizedEffectId(primaryKey, primaryId);
        int normalizedSecondaryId = normalizedEffectId(secondaryKey, secondaryId);
        PotionEffect primary = effect(primaryKey, normalizedPrimaryId);
        PotionEffect secondary = effect(secondaryKey, normalizedSecondaryId);
        boolean primaryTypedSafe = typedEffectMatchesVanillaId(primary, normalizedPrimaryId);
        boolean secondaryTypedSafe = typedEffectMatchesVanillaId(secondary, normalizedSecondaryId);

        // Keep Minestom's typed BeaconInventory state in sync only when the typed enum
        // resolves to the same vanilla mob-effect id we are about to send as raw menu data.
        // This Minestom snapshot exposes the beacon packet through PotionType and some
        // typed beacon paths can use registry ids that do not line up with the vanilla
        // beacon menu data values. A mismatched typed update can briefly or permanently
        // highlight the wrong icon even though Paper accepted/persisted the right effect.
        // The raw properties below are the authoritative client-facing selection state.
        try {
            setPowerLevel(GatewayPropertyValues.clampShort(normalizedPowerLevel));
        } catch (Throwable ignored) {
        }
        try {
            if (normalizedPrimaryId < 0 || primaryTypedSafe) {
                setFirstPotionEffect(primaryTypedSafe ? primary : null);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (normalizedSecondaryId < 0 || secondaryTypedSafe) {
                setSecondPotionEffect(secondaryTypedSafe ? secondary : null);
            }
        } catch (Throwable ignored) {
        }

        // Always send the raw vanilla beacon properties after the typed state. The 1.21.x
        // beacon menu ultimately highlights selections from these integer container data
        // values. Some Minestom builds cannot resolve every effect key (for example haste
        // vs fast_digging aliases), so a typed-only update can reset the selection even
        // though the Paper commit succeeded.
        sendGuiProperty(InventoryProperty.BEACON_POWER_LEVEL, normalizedPowerLevel);
        sendGuiProperty(InventoryProperty.BEACON_FIRST_POTION, normalizedPrimaryId);
        sendGuiProperty(InventoryProperty.BEACON_SECOND_POTION, normalizedSecondaryId);
        try {
            update();
        } catch (Throwable ignored) {
            // Property packets were already sent; update() is only a best-effort nudge for
            // runtimes that batch inventory state.
        }
    }

    @Override
    public void sendGuiProperty(InventoryProperty property, int value) {
        if (property == null) {
            return;
        }
        sendProperty(property, GatewayPropertyValues.clampShort(value));
    }

    private PotionEffect effect(String key, int id) {
        String normalized = normalizeEffectKey(key);
        if (normalized == null) {
            normalized = effectKeyByVanillaId(id);
        }
        if (normalized == null) {
            return null;
        }
        PotionEffect effect = effectFromKey(normalized);
        if (effect != null) {
            return effect;
        }
        int colon = normalized.indexOf(':');
        if (colon >= 0 && colon + 1 < normalized.length()) {
            return effectFromKey(normalized.substring(colon + 1));
        }
        return null;
    }

    private PotionEffect effectFromKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = normalizeEffectKey(key);
        for (String candidate : effectKeyCandidates(normalized == null ? key : normalized)) {
            try {
                PotionEffect effect = PotionEffect.fromKey(candidate);
                if (effect != null) {
                    return effect;
                }
            } catch (Throwable ignored) {
            }
            String constantName = candidate;
            int colon = constantName.indexOf(':');
            if (colon >= 0 && colon + 1 < constantName.length()) {
                constantName = constantName.substring(colon + 1);
            }
            constantName = constantName.toUpperCase(Locale.ROOT).replace('-', '_');
            try {
                Method valueOf = PotionEffect.class.getMethod("valueOf", String.class);
                Object value = valueOf.invoke(null, constantName);
                if (value instanceof PotionEffect effect) {
                    return effect;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private String[] effectKeyCandidates(String key) {
        String normalized = normalizeEffectKey(key);
        if (normalized == null) {
            return new String[0];
        }
        return switch (normalized) {
            case "minecraft:haste" -> new String[]{"minecraft:haste", "minecraft:fast_digging", "haste", "fast_digging"};
            case "minecraft:strength" -> new String[]{"minecraft:strength", "minecraft:increase_damage", "strength", "increase_damage"};
            case "minecraft:jump_boost" -> new String[]{"minecraft:jump_boost", "minecraft:jump", "jump_boost", "jump"};
            case "minecraft:resistance" -> new String[]{"minecraft:resistance", "minecraft:damage_resistance", "resistance", "damage_resistance"};
            case "minecraft:speed" -> new String[]{"minecraft:speed", "speed"};
            case "minecraft:regeneration" -> new String[]{"minecraft:regeneration", "regeneration"};
            default -> new String[]{normalized, normalized.substring(normalized.indexOf(':') + 1)};
        };
    }

    private int normalizedEffectId(String key, int fallbackId) {
        String normalized = normalizeEffectKey(key);
        int fromKey = beaconEffectIdByKey(normalized);
        if (fromKey >= 0) {
            return fromKey;
        }
        String fromFallback = effectKeyByVanillaId(fallbackId);
        if (fromFallback != null) {
            return fallbackId;
        }
        PotionEffect resolved = effect(normalized, fallbackId);
        int reflected = reflectedEffectId(resolved);
        if (effectKeyByVanillaId(reflected) != null) {
            return reflected;
        }
        return -1;
    }

    private boolean typedEffectMatchesVanillaId(PotionEffect effect, int vanillaId) {
        if (effect == null || vanillaId < 0) {
            return false;
        }
        int reflected = reflectedEffectId(effect);
        return reflected == vanillaId;
    }

    private int reflectedEffectId(PotionEffect effect) {
        if (effect == null) {
            return -1;
        }
        for (String methodName : new String[]{"id", "protocolId", "networkId", "registryId"}) {
            try {
                Object value = effect.getClass().getMethod(methodName).invoke(effect);
                if (value instanceof Number number && number.intValue() >= 0) {
                    return number.intValue();
                }
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private String normalizeEffectKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        int minecraft = normalized.indexOf("minecraft:");
        if (minecraft >= 0) {
            normalized = normalized.substring(minecraft);
        }
        int end = normalized.indexOf(']');
        if (end > 0) {
            normalized = normalized.substring(0, end);
        }
        if (!normalized.contains(":")) {
            normalized = "minecraft:" + normalized;
        }
        return switch (normalized) {
            case "minecraft:swiftness", "minecraft:long_swiftness", "minecraft:strong_swiftness" -> "minecraft:speed";
            case "minecraft:leaping", "minecraft:long_leaping", "minecraft:strong_leaping" -> "minecraft:jump_boost";
            case "minecraft:long_strength", "minecraft:strong_strength" -> "minecraft:strength";
            case "minecraft:long_regeneration", "minecraft:strong_regeneration" -> "minecraft:regeneration";
            case "minecraft:fast_digging" -> "minecraft:haste";
            case "minecraft:increase_damage" -> "minecraft:strength";
            case "minecraft:jump" -> "minecraft:jump_boost";
            case "minecraft:damage_resistance" -> "minecraft:resistance";
            default -> normalized;
        };
    }

    private int beaconEffectIdByKey(String normalized) {
        if (normalized == null) {
            return -1;
        }
        return switch (normalized) {
            case "minecraft:speed" -> 1;
            case "minecraft:haste" -> 3;
            case "minecraft:strength" -> 5;
            case "minecraft:jump_boost" -> 8;
            case "minecraft:regeneration" -> 10;
            case "minecraft:resistance" -> 11;
            default -> -1;
        };
    }

    private String effectKeyByVanillaId(int id) {
        return switch (id) {
            case 1 -> "minecraft:speed";
            case 3 -> "minecraft:haste";
            case 5 -> "minecraft:strength";
            case 8 -> "minecraft:jump_boost";
            case 10 -> "minecraft:regeneration";
            case 11 -> "minecraft:resistance";
            default -> null;
        };
    }
}

package com.servermesh.paper.backend;

import com.servermesh.common.player.PlayerAttributeModifierSnapshot;
import com.servermesh.common.player.PlayerAttributeSnapshot;
import com.servermesh.common.player.PlayerEffectSnapshot;
import com.servermesh.common.player.PlayerLifecycleSnapshot;
import com.servermesh.common.player.PlayerRespawnLocationSnapshot;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Captures and reapplies exact Paper-owned player gameplay/lifecycle state. */
final class PaperPlayerLifecycleCodec {
    private final AtomicLong revision = new AtomicLong();

    PlayerLifecycleSnapshot snapshot(Player player) {
        List<PlayerEffectSnapshot> effects = player.getActivePotionEffects().stream()
                .map(effect -> new PlayerEffectSnapshot(
                        effect.getType().getKey().toString(),
                        effect.getAmplifier(),
                        effect.getDuration(),
                        effect.isAmbient(),
                        effect.hasParticles(),
                        effect.hasIcon()))
                .toList();

        List<PlayerAttributeSnapshot> attributes = new ArrayList<>();
        Registry.ATTRIBUTE.stream().forEach(attribute -> {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) return;
            List<PlayerAttributeModifierSnapshot> modifiers = instance.getModifiers().stream()
                    .filter(PaperPlayerLifecycleCodec::isTransferableModifier)
                    .map(modifier -> new PlayerAttributeModifierSnapshot(
                            modifier.getKey().toString(),
                            modifier.getAmount(),
                            modifier.getOperation().name(),
                            modifier.getSlotGroup().toString()))
                    .toList();
            attributes.add(new PlayerAttributeSnapshot(attribute.getKey().toString(),
                    instance.getBaseValue(), modifiers));
        });

        Map<String, Integer> cooldowns = new LinkedHashMap<>();
        for (Material material : Material.values()) {
            if (!material.isItem() || material.isAir() || !player.hasCooldown(material)) continue;
            int ticks = player.getCooldown(material);
            if (ticks > 0) cooldowns.put(material.getKey().toString(), ticks);
        }

        Map<String, Integer> statistics = new LinkedHashMap<>();
        for (Statistic statistic : Statistic.values()) {
            if (statistic.getType() != Statistic.Type.UNTYPED) continue;
            int value = player.getStatistic(statistic);
            if (value != 0) statistics.put(statistic.name(), value);
        }

        Vector velocity = player.getVelocity();
        return new PlayerLifecycleSnapshot(
                player.getHealth(),
                currentMaxHealth(player),
                player.getFoodLevel(),
                player.getSaturation(),
                player.getExhaustion(),
                player.getAbsorptionAmount(),
                player.getGameMode().name().toLowerCase(Locale.ROOT),
                player.getAllowFlight(),
                player.isFlying(),
                player.getLevel(),
                player.getExp(),
                player.getTotalExperience(),
                effects,
                attributes,
                cooldowns,
                player.getFireTicks(),
                player.getRemainingAir(),
                player.getMaximumAir(),
                player.getFallDistance(),
                readIntMethod(player, "getPortalCooldown", 0),
                player.getNoDamageTicks(),
                velocity.getX(), velocity.getY(), velocity.getZ(),
                snapshotRespawnLocation(player),
                statistics,
                !player.isDead() && player.getHealth() > 0.0D,
                revision.incrementAndGet(),
                System.currentTimeMillis());
    }

    void apply(Player player, PlayerLifecycleSnapshot state) {
        if (state == null) return;

        applyAttributes(player, state.attributes());
        clearAndApplyEffects(player, state.effects());
        clearAndApplyCooldowns(player, state.cooldowns());
        applyStatistics(player, state.statistics());
        applyRespawnLocation(player, state.respawnLocation());

        player.setGameMode(parseGameMode(state.gameMode()));
        player.setFoodLevel(state.food());
        player.setSaturation(state.saturation());
        player.setExhaustion(state.exhaustion());
        player.setAbsorptionAmount(state.absorption());
        player.setLevel(state.experienceLevel());
        player.setExp(state.experienceProgress());
        player.setTotalExperience(state.totalExperience());
        player.setAllowFlight(state.allowFlying());
        player.setFlying(state.allowFlying() && state.flying());
        player.setFireTicks(state.fireTicks());
        player.setMaximumAir(state.maximumAir());
        player.setRemainingAir(Math.min(state.maximumAir(), state.remainingAir()));
        player.setFallDistance(state.fallDistance());
        invokeIntSetter(player, "setPortalCooldown", state.portalCooldown());
        player.setNoDamageTicks(state.noDamageTicks());
        player.setVelocity(new Vector(state.velocityX(), state.velocityY(), state.velocityZ()));

        double currentMaxHealth = currentMaxHealth(player);
        if (!state.alive() || state.health() <= 0.0D) {
            player.setHealth(0.0D);
        } else {
            double targetHealth = Math.max(0.0001D, Math.min(currentMaxHealth, state.health()));
            player.setHealth(targetHealth);
        }
    }

    private static double currentMaxHealth(Player player) {
        AttributeInstance instance = player.getAttribute(Attribute.MAX_HEALTH);
        if (instance == null || !Double.isFinite(instance.getValue())) return 20.0D;
        return Math.max(1.0D, instance.getValue());
    }

    private static void clearAndApplyEffects(Player player, List<PlayerEffectSnapshot> effects) {
        for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
        for (PlayerEffectSnapshot effect : effects) {
            NamespacedKey key = NamespacedKey.fromString(effect.effectKey());
            if (key == null) continue;
            PotionEffectType type = Registry.MOB_EFFECT.get(key);
            if (type == null) continue;
            player.addPotionEffect(new PotionEffect(type, effect.durationTicks(), effect.amplifier(),
                    effect.ambient(), effect.particles(), effect.icon()), true);
        }
    }

    private static void applyAttributes(Player player, List<PlayerAttributeSnapshot> attributes) {
        for (PlayerAttributeSnapshot state : attributes) {
            NamespacedKey key = NamespacedKey.fromString(state.attributeKey());
            if (key == null) continue;
            Attribute attribute = Registry.ATTRIBUTE.get(key);
            if (attribute == null) continue;
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) continue;

            instance.setBaseValue(state.baseValue());
            for (AttributeModifier modifier : List.copyOf(instance.getModifiers())) {
                if (isTransferableModifier(modifier)) instance.removeModifier(modifier);
            }
            for (PlayerAttributeModifierSnapshot modifier : state.modifiers()) {
                NamespacedKey modifierKey = NamespacedKey.fromString(modifier.key());
                if (modifierKey == null) continue;
                try {
                    AttributeModifier.Operation operation = AttributeModifier.Operation.valueOf(
                            modifier.operation().toUpperCase(Locale.ROOT));
                    EquipmentSlotGroup slotGroup = EquipmentSlotGroup.getByName(
                            modifier.slotGroup().toLowerCase(Locale.ROOT));
                    if (slotGroup == null) slotGroup = EquipmentSlotGroup.ANY;
                    instance.addModifier(new AttributeModifier(modifierKey, modifier.amount(), operation, slotGroup));
                } catch (IllegalArgumentException ignored) {
                    // Reject one malformed or duplicate modifier without losing the rest of the state.
                }
            }
        }
    }

    private static boolean isTransferableModifier(AttributeModifier modifier) {
        return modifier != null
                && !NamespacedKey.MINECRAFT.equals(modifier.getKey().getNamespace())
                && modifier.getSlotGroup() == EquipmentSlotGroup.ANY;
    }

    private static void clearAndApplyCooldowns(Player player, Map<String, Integer> cooldowns) {
        for (Material material : Material.values()) {
            if (material.isItem() && !material.isAir() && player.hasCooldown(material)) {
                player.setCooldown(material, 0);
            }
        }
        for (Map.Entry<String, Integer> entry : cooldowns.entrySet()) {
            Material material = Material.matchMaterial(entry.getKey());
            if (material == null || !material.isItem() || material.isAir()) continue;
            player.setCooldown(material, Math.max(0, entry.getValue()));
        }
    }

    private static void applyStatistics(Player player, Map<String, Integer> statistics) {
        for (Statistic statistic : Statistic.values()) {
            if (statistic.getType() == Statistic.Type.UNTYPED) player.setStatistic(statistic, 0);
        }
        for (Map.Entry<String, Integer> entry : statistics.entrySet()) {
            try {
                Statistic statistic = Statistic.valueOf(entry.getKey());
                if (statistic.getType() == Statistic.Type.UNTYPED) {
                    player.setStatistic(statistic, Math.max(0, entry.getValue()));
                }
            } catch (IllegalArgumentException ignored) {
                // Unknown statistics can be introduced by a newer Paper version.
            }
        }
    }

    private static PlayerRespawnLocationSnapshot snapshotRespawnLocation(Player player) {
        Location location = invokeLocationGetter(player, "getRespawnLocation");
        if (location == null) location = invokeLocationGetter(player, "getBedSpawnLocation");
        if (location == null || location.getWorld() == null) return null;
        boolean forced = readBooleanMethod(player, "isRespawnLocationForced", false);
        return new PlayerRespawnLocationSnapshot(location.getWorld().getName(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(), forced);
    }

    private static void applyRespawnLocation(Player player, PlayerRespawnLocationSnapshot state) {
        if (state == null || state.worldName().isBlank()) return;
        World world = Bukkit.getWorld(state.worldName());
        if (world == null) return;
        Location location = new Location(world, state.x(), state.y(), state.z(), state.yaw(), state.pitch());
        if (invokeRespawnSetter(player, "setRespawnLocation", location, state.forced())) return;
        invokeRespawnSetter(player, "setBedSpawnLocation", location, state.forced());
    }

    private static Location invokeLocationGetter(Player player, String methodName) {
        try {
            Method method = player.getClass().getMethod(methodName);
            Object value = method.invoke(player);
            return value instanceof Location location ? location : null;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return null;
        }
    }

    private static boolean invokeRespawnSetter(Player player, String methodName, Location location, boolean forced) {
        try {
            Method method = player.getClass().getMethod(methodName, Location.class, boolean.class);
            method.invoke(player, location, forced);
            return true;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return false;
        }
    }

    private static int readIntMethod(Player player, String methodName, int fallback) {
        try {
            Object value = player.getClass().getMethod(methodName).invoke(player);
            return value instanceof Number number ? number.intValue() : fallback;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return fallback;
        }
    }

    private static boolean readBooleanMethod(Player player, String methodName, boolean fallback) {
        try {
            Object value = player.getClass().getMethod(methodName).invoke(player);
            return value instanceof Boolean bool ? bool : fallback;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return fallback;
        }
    }

    private static void invokeIntSetter(Player player, String methodName, int value) {
        try {
            player.getClass().getMethod(methodName, int.class).invoke(player, value);
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            // Older Paper versions simply omit this state.
        }
    }

    private static GameMode parseGameMode(String value) {
        if (value == null || value.isBlank()) return GameMode.SURVIVAL;
        try {
            return GameMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return GameMode.SURVIVAL;
        }
    }
}

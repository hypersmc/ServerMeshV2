package com.servermesh.gateway.player;

import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.world.MeshDimension;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;

import java.lang.reflect.Method;
import java.util.Locale;

/** Utility for converting the real gateway-connected Minestom player into the mesh player protocol. */
public final class GatewayPlayerSnapshots {
    private GatewayPlayerSnapshots() {}

    public static PlayerSnapshot snapshot(Player player, Pos pos, boolean onGround, long sequence, String authorityShardId) {
        return snapshot(player, pos, onGround, sequence, authorityShardId, MeshDimension.OVERWORLD);
    }

    public static PlayerSnapshot snapshot(Player player, Pos pos, boolean onGround, long sequence, String authorityShardId, String dimension) {
        double health = Math.max(0.0D, (double) player.getHealth());
        String gameMode = gameModeKey(player);
        ArmorStats armor = armorStats(player);
        return new PlayerSnapshot(
                player.getUuid(),
                player.getUsername(),
                sequence,
                MeshDimension.normalize(dimension),
                pose(pos),
                onGround,
                authorityShardId,
                health,
                Math.max(20.0D, health),
                player.getFood(),
                readFloat(player, "getFoodSaturation", readFloat(player, "getSaturation", 5.0F)),
                readDouble(player, "getAdditionalHearts", readDouble(player, "getAbsorption", 0.0D)),
                armor.armorPoints(),
                armor.armorToughness(),
                gameMode,
                shouldAllowFlying(gameMode, player),
                readBoolean(player, "isFlying", readBoolean(player, "getFlying", false)),
                readInt(player, "getLevel", readInt(player, "getExpLevel", 0)),
                readFloat(player, "getExp", readFloat(player, "getExperience", 0.0F)),
                health > 0.0D,
                System.currentTimeMillis()
        );
    }

    public static PlayerPose pose(Pos pos) {
        return new PlayerPose(pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
    }

    public static String gameModeKey(Player player) {
        if (player == null || player.getGameMode() == null) {
            return "survival";
        }
        return normalizeGameMode(player.getGameMode().name());
    }

    public static String normalizeGameMode(String value) {
        if (value == null || value.isBlank()) return "survival";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("minecraft:")) normalized = normalized.substring("minecraft:".length());
        return switch (normalized) {
            case "creative", "spectator", "adventure" -> normalized;
            default -> "survival";
        };
    }

    public static GameMode parseGameMode(String value) {
        String normalized = normalizeGameMode(value);
        return switch (normalized) {
            case "creative" -> GameMode.CREATIVE;
            case "spectator" -> GameMode.SPECTATOR;
            case "adventure" -> GameMode.ADVENTURE;
            default -> GameMode.SURVIVAL;
        };
    }

    public static boolean shouldAllowFlying(String gameMode, Player player) {
        String normalized = normalizeGameMode(gameMode);
        if (normalized.equals("creative") || normalized.equals("spectator")) return true;
        return readBoolean(player, "isAllowFlying", readBoolean(player, "getAllowFlying", false));
    }

    public static void applyGameMode(Player player, String gameMode, boolean allowFlying, boolean flying) {
        if (player == null) return;
        GameMode parsed = parseGameMode(gameMode);
        if (player.getGameMode() != parsed) {
            try {
                player.setGameMode(parsed);
            } catch (IllegalStateException e) {
                // Minestom rejects play-state packets such as PlayerAbilitiesPacket while
                // a connection is still in SERVER_CONFIGURATION. Callers also avoid that
                // phase, but keep this guard so an early sync cannot crash the gateway.
                return;
            } catch (Throwable ignored) {
                return;
            }
        }
        boolean effectiveAllowFlying = allowFlying || parsed == GameMode.CREATIVE || parsed == GameMode.SPECTATOR;
        try {
            player.setAllowFlying(effectiveAllowFlying);
        } catch (IllegalStateException e) {
            return;
        } catch (Throwable ignored) {
        }
        if (!effectiveAllowFlying) {
            writeBoolean(player, "setFlying", false);
        } else if (flying) {
            writeBoolean(player, "setFlying", true);
        }
    }

    public static void applyBackendAbilities(Player player,
                                               boolean invulnerable,
                                               boolean allowFlying,
                                               boolean flying,
                                               boolean instantBreak,
                                               float flyingSpeed,
                                               float fieldViewModifier) {
        if (player == null) return;
        try {
            player.setInvulnerable(invulnerable);
            player.setAllowFlying(allowFlying);
            player.setInstantBreak(instantBreak);
            player.setFlyingSpeed(flyingSpeed);
            player.setFieldViewModifier(fieldViewModifier);
            player.setFlying(allowFlying && flying);
        } catch (IllegalStateException ignored) {
            // Ignore transient configuration-state writes during the login boundary.
        } catch (Throwable ignored) {
        }
    }

    private static ArmorStats armorStats(Player player) {
        double armor = 0.0D;
        double toughness = 0.0D;
        if (player == null) return new ArmorStats(0.0D, 0.0D);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            String name = slot.name().toLowerCase(Locale.ROOT);
            if (!isArmorSlotName(name)) continue;
            ItemStack stack;
            try {
                stack = player.getEquipment(slot);
            } catch (Throwable ignored) {
                continue;
            }
            ArmorStats itemStats = armorStats(stack);
            armor += itemStats.armorPoints();
            toughness += itemStats.armorToughness();
        }
        return new ArmorStats(armor, toughness);
    }

    private static boolean isArmorSlotName(String name) {
        return name.contains("head") || name.contains("helmet")
                || name.contains("chest") || name.contains("body")
                || name.contains("legs") || name.contains("leggings")
                || name.contains("feet") || name.contains("boots");
    }

    private static ArmorStats armorStats(ItemStack stack) {
        if (stack == null || stack.isAir() || stack.material() == null) return new ArmorStats(0.0D, 0.0D);
        String key = stack.material().key().asString().toLowerCase(Locale.ROOT);
        double armor = switch (key) {
            case "minecraft:leather_helmet", "minecraft:golden_helmet", "minecraft:chainmail_helmet" -> 2.0D;
            case "minecraft:iron_helmet", "minecraft:diamond_helmet", "minecraft:netherite_helmet", "minecraft:turtle_helmet" -> 3.0D;
            case "minecraft:leather_chestplate" -> 3.0D;
            case "minecraft:golden_chestplate", "minecraft:chainmail_chestplate" -> 5.0D;
            case "minecraft:iron_chestplate" -> 6.0D;
            case "minecraft:diamond_chestplate", "minecraft:netherite_chestplate" -> 8.0D;
            case "minecraft:leather_leggings" -> 2.0D;
            case "minecraft:golden_leggings" -> 3.0D;
            case "minecraft:chainmail_leggings" -> 4.0D;
            case "minecraft:iron_leggings" -> 5.0D;
            case "minecraft:diamond_leggings", "minecraft:netherite_leggings" -> 6.0D;
            case "minecraft:leather_boots", "minecraft:golden_boots", "minecraft:chainmail_boots" -> 1.0D;
            case "minecraft:iron_boots" -> 2.0D;
            case "minecraft:diamond_boots", "minecraft:netherite_boots" -> 3.0D;
            default -> 0.0D;
        };
        double toughness = key.startsWith("minecraft:diamond_") ? 2.0D : key.startsWith("minecraft:netherite_") ? 3.0D : 0.0D;
        return new ArmorStats(armor, toughness);
    }

    private static boolean readBoolean(Object target, String method, boolean fallback) {
        Object value = invokeNoArg(target, method);
        return value instanceof Boolean b ? b : fallback;
    }

    private static int readInt(Object target, String method, int fallback) {
        Object value = invokeNoArg(target, method);
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static float readFloat(Object target, String method, float fallback) {
        Object value = invokeNoArg(target, method);
        return value instanceof Number n ? n.floatValue() : fallback;
    }

    private static double readDouble(Object target, String method, double fallback) {
        Object value = invokeNoArg(target, method);
        return value instanceof Number n ? n.doubleValue() : fallback;
    }

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null || methodName == null) return null;
        try {
            Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeBoolean(Object target, String methodName, boolean value) {
        if (target == null || methodName == null) return;
        try {
            Method method = target.getClass().getMethod(methodName, boolean.class);
            method.setAccessible(true);
            method.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    private record ArmorStats(double armorPoints, double armorToughness) {}
}

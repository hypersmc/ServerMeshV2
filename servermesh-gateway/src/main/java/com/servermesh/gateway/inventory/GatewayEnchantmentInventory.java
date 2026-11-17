package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.InventoryProperty;
import net.minestom.server.inventory.type.EnchantmentTableInventory;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.registry.RegistryKey;

/** ServerMesh enchanting menu with access to vanilla property packets. */
public final class GatewayEnchantmentInventory extends EnchantmentTableInventory implements GatewayPropertyInventory {
    public GatewayEnchantmentInventory(String title) {
        super(title);
    }

    public void applySeed(int seed) {
        try {
            setSeed(GatewayPropertyValues.clampShort(seed));
        } catch (Throwable ignored) {
            sendGuiProperty(InventoryProperty.ENCHANTMENT_TABLE_SEED, seed);
        }
    }

    public void applyOffer(int index, int levelRequirement, String enchantmentKey, int enchantmentLevel) {
        EnchantmentSlot slot = slot(index);
        if (slot == null) {
            return;
        }
        try {
            setLevelRequirement(slot, GatewayPropertyValues.clampShort(Math.max(0, levelRequirement)));
            setEnchantmentShown(slot, registryKey(enchantmentKey));
            setEnchantmentLevel(slot, GatewayPropertyValues.clampShort(enchantmentLevel <= 0 ? -1 : enchantmentLevel));
        } catch (Throwable ignored) {
            // Fall back to raw property packets for older/forked Minestom builds.
            sendGuiProperty(levelRequirementProperty(index), levelRequirement);
            sendGuiProperty(enchantmentIdProperty(index), enchantmentKey == null || enchantmentKey.isBlank() ? -1 : 0);
            sendGuiProperty(enchantmentLevelProperty(index), enchantmentLevel <= 0 ? -1 : enchantmentLevel);
        }
    }

    @Override
    public void sendGuiProperty(InventoryProperty property, int value) {
        if (property == null) {
            return;
        }
        sendProperty(property, GatewayPropertyValues.clampShort(value));
    }

    private EnchantmentSlot slot(int index) {
        return switch (index) {
            case 0 -> EnchantmentSlot.TOP;
            case 1 -> EnchantmentSlot.MIDDLE;
            case 2 -> EnchantmentSlot.BOTTOM;
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private RegistryKey<Enchantment> registryKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase();
        if (!normalized.contains(":")) {
            normalized = "minecraft:" + normalized;
        }
        return (RegistryKey<Enchantment>) (RegistryKey<?>) RegistryKey.unsafeOf(normalized);
    }

    private InventoryProperty levelRequirementProperty(int index) {
        return switch (index) {
            case 0 -> InventoryProperty.ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_TOP;
            case 1 -> InventoryProperty.ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_MIDDLE;
            default -> InventoryProperty.ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_BOTTOM;
        };
    }

    private InventoryProperty enchantmentIdProperty(int index) {
        return switch (index) {
            case 0 -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_ID_TOP;
            case 1 -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_ID_MIDDLE;
            default -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_ID_BOTTOM;
        };
    }

    private InventoryProperty enchantmentLevelProperty(int index) {
        return switch (index) {
            case 0 -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_LEVEL_TOP;
            case 1 -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_LEVEL_MIDDLE;
            default -> InventoryProperty.ENCHANTMENT_TABLE_ENCH_LEVEL_BOTTOM;
        };
    }
}

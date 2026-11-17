package com.servermesh.paper.item;

import com.servermesh.common.blockentity.DurabilityItemData;

import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

/** Converts Bukkit durability metadata to and from ServerMesh structured item data. */
public final class PaperDurabilityItemBridge {
    private PaperDurabilityItemBridge() {
    }

    public static String structuredData(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getType().getMaxDurability() <= 0
                || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return null;
        }
        return DurabilityItemData.encode(
                Math.max(0, damageable.getDamage()),
                Math.max(0, stack.getType().getMaxDurability()));
    }

    public static void apply(ItemStack stack, String itemData) {
        if (stack == null || stack.getType().isAir() || !DurabilityItemData.hasDamage(itemData)) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return;
        }
        int materialMax = Math.max(0, stack.getType().getMaxDurability());
        int encodedMax = DurabilityItemData.maxDamage(itemData);
        int max = encodedMax > 0 ? encodedMax : materialMax;
        int damage = Math.max(0, DurabilityItemData.damage(itemData));
        if (max > 0) {
            damage = Math.min(damage, max - 1);
        }
        damageable.setDamage(damage);
        stack.setItemMeta(damageable);
    }
}

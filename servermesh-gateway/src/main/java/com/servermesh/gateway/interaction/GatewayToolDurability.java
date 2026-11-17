package com.servermesh.gateway.interaction;

import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;

/** Applies first-pass vanilla tool wear after an authoritative Survival block break succeeds. */
public final class GatewayToolDurability {
    private GatewayToolDurability() {
    }

    public static void damageAfterSuccessfulBreak(Player player, ItemStack expectedTool) {
        if (player == null || expectedTool == null || expectedTool.isAir()
                || player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!player.isOnline() || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            ItemStack held = player.getEquipment(EquipmentSlot.MAIN_HAND);
            if (held == null || held.isAir() || !held.isSimilar(expectedTool)
                    || !held.has(DataComponents.MAX_DAMAGE) || held.has(DataComponents.UNBREAKABLE)) {
                return;
            }
            ItemStack damaged = held.damage(1);
            if (damaged.equals(held)) {
                return;
            }
            player.setEquipment(EquipmentSlot.MAIN_HAND, damaged);
            player.getInventory().update(player);
            Integer damageValue = damaged.isAir() ? null : damaged.get(DataComponents.DAMAGE);
            int damage = damaged.isAir() ? -1 : Math.max(0, damageValue == null ? 0 : damageValue);
            System.out.printf("[gateway] tool durability player=%s item=%s damage=%d%n",
                    player.getUsername(), held.material().key().asString(), damage);
        });
    }
}

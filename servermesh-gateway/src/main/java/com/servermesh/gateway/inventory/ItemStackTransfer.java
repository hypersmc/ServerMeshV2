package com.servermesh.gateway.inventory;

import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.item.ItemStack;

import java.util.Locale;

/**
 * Small deterministic item-stack movement helpers used by the gateway's
 * transaction path. These helpers are intentionally side-effecting only where
 * the method name says insertion/removal is happening.
 */
public final class ItemStackTransfer {
    private ItemStackTransfer() {
    }

    public static ItemMoveResult insertIntoContainer(Inventory inventory, ItemStack source, int[] destinationSlots) {
        if (inventory == null || isEmptyItem(source) || destinationSlots == null || destinationSlots.length == 0) {
            return new ItemMoveResult(0);
        }
        int remaining = source.amount();
        for (int slot : destinationSlots) {
            if (remaining <= 0) {
                break;
            }
            if (slot < 0 || slot >= inventory.getSize()) {
                continue;
            }
            ItemStack existing = inventory.getItemStack(slot);
            if (!isEmptyItem(existing) && canStack(existing, source)) {
                int moved = Math.min(remaining, stackRoom(existing));
                if (moved > 0) {
                    setInventorySlot(inventory, slot, incrementItem(existing, moved));
                    remaining -= moved;
                }
            }
        }
        for (int slot : destinationSlots) {
            if (remaining <= 0) {
                break;
            }
            if (slot < 0 || slot >= inventory.getSize()) {
                continue;
            }
            ItemStack existing = inventory.getItemStack(slot);
            if (isEmptyItem(existing)) {
                int moved = Math.min(remaining, maxStackSize(source));
                if (moved > 0) {
                    setInventorySlot(inventory, slot, copyAmount(source, moved));
                    remaining -= moved;
                }
            }
        }
        return new ItemMoveResult(source.amount() - remaining);
    }

    public static ItemMoveResult insertIntoPlayerInventory(Player player, ItemStack source, int[] destinationSlots) {
        if (player == null || isEmptyItem(source) || destinationSlots == null || destinationSlots.length == 0) {
            return new ItemMoveResult(0);
        }
        int remaining = source.amount();
        for (int slot : destinationSlots) {
            if (remaining <= 0) {
                break;
            }
            if (!GatewayInventorySlots.isUsablePlayerStorageSlot(slot)) {
                continue;
            }
            ItemStack existing = player.getInventory().getItemStack(slot);
            if (!isEmptyItem(existing) && canStack(existing, source)) {
                int moved = Math.min(remaining, stackRoom(existing));
                if (moved > 0) {
                    player.getInventory().setItemStack(slot, incrementItem(existing, moved));
                    remaining -= moved;
                }
            }
        }
        for (int slot : destinationSlots) {
            if (remaining <= 0) {
                break;
            }
            if (!GatewayInventorySlots.isUsablePlayerStorageSlot(slot)) {
                continue;
            }
            ItemStack existing = player.getInventory().getItemStack(slot);
            if (isEmptyItem(existing)) {
                int moved = Math.min(remaining, maxStackSize(source));
                if (moved > 0) {
                    player.getInventory().setItemStack(slot, copyAmount(source, moved));
                    remaining -= moved;
                }
            }
        }
        return new ItemMoveResult(source.amount() - remaining);
    }

    public static void setInventorySlot(Inventory inventory, int slot, ItemStack item) {
        inventory.setItemStack(slot, item == null ? ItemStack.AIR : item);
    }

    public static ItemStack incrementItem(ItemStack item, int amount) {
        if (isEmptyItem(item) || amount <= 0) {
            return item;
        }
        return copyAmount(item, item.amount() + amount);
    }

    public static ItemStack decrementItem(ItemStack item, int amount) {
        if (isEmptyItem(item) || amount <= 0) {
            return item;
        }
        int remaining = item.amount() - amount;
        return remaining <= 0 ? ItemStack.AIR : copyAmount(item, remaining);
    }

    public static ItemStack copyAmount(ItemStack item, int amount) {
        if (isEmptyItem(item) || amount <= 0) {
            return ItemStack.AIR;
        }
        try {
            return item.withAmount(amount);
        } catch (Throwable ignored) {
            return ItemStack.of(item.material(), amount);
        }
    }

    public static boolean canStack(ItemStack existing, ItemStack incoming) {
        if (isEmptyItem(existing) || isEmptyItem(incoming)) {
            return false;
        }
        if (existing.amount() >= maxStackSize(existing)) {
            return false;
        }
        try {
            return existing.isSimilar(incoming);
        } catch (Throwable ignored) {
            return existing.material() == incoming.material();
        }
    }

    public static boolean sameItemStackShell(ItemStack a, ItemStack b) {
        if (isEmptyItem(a) || isEmptyItem(b)) {
            return false;
        }
        if (a.material() != b.material()) {
            return false;
        }
        try {
            return a.isSimilar(b);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isEmptyItem(ItemStack item) {
        return item == null || item.isAir() || item.material() == null || item.amount() <= 0;
    }

    public static int stackRoom(ItemStack item) {
        return Math.max(0, maxStackSize(item) - (isEmptyItem(item) ? 0 : item.amount()));
    }

    public static int maxStackSize(ItemStack item) {
        if (isEmptyItem(item)) {
            return 64;
        }
        try {
            return Math.max(1, item.maxStackSize());
        } catch (Throwable ignored) {
            return 64;
        }
    }

    public static String materialKey(ItemStack item) {
        return isEmptyItem(item) ? "minecraft:air" : item.material().key().asString().toLowerCase(Locale.ROOT);
    }
}
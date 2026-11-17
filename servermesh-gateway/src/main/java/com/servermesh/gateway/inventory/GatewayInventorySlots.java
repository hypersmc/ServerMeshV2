package com.servermesh.gateway.inventory;

/**
 * Slot conversion helpers for gateway container windows.
 *
 * Keep this logic outside BlockInteractionRouter so raw protocol/window slots,
 * Minestom player-inventory slots, and top-inventory slots are not mixed again.
 */
public final class GatewayInventorySlots {
    private GatewayInventorySlots() {
    }

    public static int rawWindowSlotToPlayerInventorySlot(int rawSlot, int topInventorySize) {
        if (rawSlot < topInventorySize) {
            return -1;
        }
        Integer reflected = tryMinestomWindowSlotConversion(rawSlot, topInventorySize);
        if (reflected != null && isUsablePlayerStorageSlot(reflected)) {
            return reflected;
        }
        int offset = rawSlot - topInventorySize;
        if (offset >= 0 && offset < 27) {
            return offset + 9;
        }
        if (offset >= 27 && offset < 36) {
            return offset - 27;
        }
        return -1;
    }

    public static int[] playerMainThenHotbarSlots() {
        int[] slots = new int[36];
        int index = 0;
        for (int slot = 9; slot <= 35; slot++) {
            slots[index++] = slot;
        }
        for (int slot = 0; slot <= 8; slot++) {
            slots[index++] = slot;
        }
        return slots;
    }

    public static boolean isUsablePlayerStorageSlot(int slot) {
        return slot >= 0 && slot <= 35;
    }

    private static Integer tryMinestomWindowSlotConversion(int rawSlot, int topInventorySize) {
        try {
            Class<?> util = Class.forName("net.minestom.server.utils.inventory.PlayerInventoryUtils");
            try {
                Object value = util.getMethod("convertWindowSlotToMinestomSlot", int.class, int.class).invoke(null, rawSlot, topInventorySize);
                return value instanceof Number number ? number.intValue() : null;
            } catch (NoSuchMethodException ignored) {
                Object value = util.getMethod("protocolToMinestom", int.class, int.class).invoke(null, rawSlot, topInventorySize);
                return value instanceof Number number ? number.intValue() : null;
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }
}
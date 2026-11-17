package com.servermesh.common.player;

/** Stable keyed Bukkit attribute modifier transferred between Paper shards. */
public record PlayerAttributeModifierSnapshot(
        String key,
        double amount,
        String operation,
        String slotGroup
) {
    public PlayerAttributeModifierSnapshot {
        key = key == null ? "" : key.trim();
        if (!Double.isFinite(amount)) amount = 0.0D;
        operation = operation == null ? "ADD_NUMBER" : operation.trim();
        slotGroup = slotGroup == null ? "ANY" : slotGroup.trim();
    }
}

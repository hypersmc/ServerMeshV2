package com.servermesh.common.player;

import java.util.List;

/** Base value and explicit modifiers for one Paper player attribute. */
public record PlayerAttributeSnapshot(
        String attributeKey,
        double baseValue,
        List<PlayerAttributeModifierSnapshot> modifiers
) {
    public PlayerAttributeSnapshot {
        attributeKey = attributeKey == null ? "" : attributeKey.trim();
        if (!Double.isFinite(baseValue)) baseValue = 0.0D;
        modifiers = modifiers == null ? List.of() : List.copyOf(modifiers);
    }
}

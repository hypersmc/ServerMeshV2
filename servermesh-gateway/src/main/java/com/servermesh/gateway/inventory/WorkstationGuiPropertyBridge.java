package com.servermesh.gateway.inventory;

import com.servermesh.common.workstation.WorkstationDataCodec;
import com.servermesh.common.workstation.WorkstationSnapshot;
import net.minestom.server.inventory.InventoryProperty;

/** Applies Paper-authored vanilla window properties for transient workstation GUIs. */
public final class WorkstationGuiPropertyBridge {
    public void apply(WorkstationSession session, WorkstationSnapshot snapshot) {
        if (session == null || snapshot == null || !(session.inventory instanceof GatewayPropertyInventory inventory)) {
            return;
        }
        String data = snapshot.guiData();
        if (data == null || data.isBlank()) {
            return;
        }
        switch (session.definition) {
            case BEACON -> applyBeacon(inventory, data);
            case ENCHANTING_TABLE -> applyEnchanting(inventory, data);
            case ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL ->
                    send(inventory, "ANVIL_REPAIR_COST", WorkstationDataCodec.getInt(data, "anvil_cost", 0));
            case LOOM ->
                    send(inventory, "LOOM_SELECTED_PATTERN", WorkstationDataCodec.getInt(data, "loom_selected", -1));
            default -> {
            }
        }
    }

    private void applyBeacon(GatewayPropertyInventory inventory, String data) {
        int tier = WorkstationDataCodec.getInt(data, "beacon_tier", 0);
        int primaryId = WorkstationDataCodec.getInt(data, "beacon_primary_id", -1);
        int secondaryId = WorkstationDataCodec.getInt(data, "beacon_secondary_id", -1);
        String primaryKey = WorkstationDataCodec.get(data, "beacon_primary_key");
        String secondaryKey = WorkstationDataCodec.get(data, "beacon_secondary_key");
        if (inventory instanceof GatewayBeaconInventory beaconInventory) {
            beaconInventory.applyBeaconState(tier, primaryKey, secondaryKey, primaryId, secondaryId);
            return;
        }
        send(inventory, "BEACON_POWER_LEVEL", tier);
        send(inventory, "BEACON_FIRST_POTION", primaryId);
        send(inventory, "BEACON_SECOND_POTION", secondaryId);
    }

    private void applyEnchanting(GatewayPropertyInventory inventory, String data) {
        int seed = WorkstationDataCodec.getInt(data, "enchant_seed", 0);
        if (inventory instanceof GatewayEnchantmentInventory enchantmentInventory) {
            enchantmentInventory.applySeed(seed);
            for (int i = 0; i < 3; i++) {
                enchantmentInventory.applyOffer(
                        i,
                        WorkstationDataCodec.getInt(data, "enchant_cost_" + i, 0),
                        WorkstationDataCodec.get(data, "enchant_key_" + i),
                        WorkstationDataCodec.getInt(data, "enchant_level_" + i, -1));
            }
            return;
        }
        send(inventory, "ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_TOP", WorkstationDataCodec.getInt(data, "enchant_cost_0", 0));
        send(inventory, "ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_MIDDLE", WorkstationDataCodec.getInt(data, "enchant_cost_1", 0));
        send(inventory, "ENCHANTMENT_TABLE_LEVEL_REQUIREMENT_BOTTOM", WorkstationDataCodec.getInt(data, "enchant_cost_2", 0));
        send(inventory, "ENCHANTMENT_TABLE_SEED", seed);
        send(inventory, "ENCHANTMENT_TABLE_ENCH_ID_TOP", WorkstationDataCodec.getInt(data, "enchant_id_0", -1));
        send(inventory, "ENCHANTMENT_TABLE_ENCH_ID_MIDDLE", WorkstationDataCodec.getInt(data, "enchant_id_1", -1));
        send(inventory, "ENCHANTMENT_TABLE_ENCH_ID_BOTTOM", WorkstationDataCodec.getInt(data, "enchant_id_2", -1));
        send(inventory, "ENCHANTMENT_TABLE_ENCH_LEVEL_TOP", WorkstationDataCodec.getInt(data, "enchant_level_0", -1));
        send(inventory, "ENCHANTMENT_TABLE_ENCH_LEVEL_MIDDLE", WorkstationDataCodec.getInt(data, "enchant_level_1", -1));
        send(inventory, "ENCHANTMENT_TABLE_ENCH_LEVEL_BOTTOM", WorkstationDataCodec.getInt(data, "enchant_level_2", -1));
    }

    private void send(GatewayPropertyInventory inventory, String propertyName, int value) {
        try {
            inventory.sendGuiProperty(InventoryProperty.valueOf(propertyName), value);
        } catch (IllegalArgumentException ignored) {
            // Older Minestom snapshots can miss newly-added menu properties. Missing
            // properties should degrade to item/slot sync rather than breaking the session.
        }
    }
}

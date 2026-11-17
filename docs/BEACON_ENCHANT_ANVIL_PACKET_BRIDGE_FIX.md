# Beacon / Enchant / Anvil Packet Bridge Fix

Follow-up to the first Beacon, Enchanting Table, Anvil, and Loom pass.

## Problem

Manual testing showed:

- Enchanting offers rendered, but clicking any enchantment did nothing.
- Anvil rename/book merging mostly worked, but incompatible enchanted books still needed a no-op/result guard.
- Beacon accepted payment but did not persist the selected effect.

The shared issue is that several special vanilla menus are not normal slot-only containers. Their meaningful user actions are carried by menu packets/button packets rather than result-slot clicks.

## Gateway packet observer bridge

Minestom only emits `PlayerPacketEvent` for packets that have a registered listener. Some Minestom snapshots do not register a default play listener for special menu packets such as `ClientClickWindowButtonPacket` and `ClientSetBeaconEffectPacket`.

ServerMesh now registers a no-op play listener for those packet classes only when Minestom does not already have one. This lets `PlayerPacketEvent` fire so `BlockInteractionRouter` can observe and route the menu action to Paper, without overriding built-in Minestom behavior when it exists.

This specifically targets enchanting table button clicks and other slotless workstation button actions.

## Typed workstation inventories

Beacon, enchanting table, and anvil windows now use Minestom's typed inventory subclasses instead of only the generic `Inventory` base class:

- `GatewayBeaconInventory`
- `GatewayEnchantmentInventory`
- `GatewayAnvilInventory`

All implement `GatewayPropertyInventory`, so Paper-authored menu properties can still be applied through the gateway.

## Beacon safety

Beacon effect commits now verify that Paper/Bukkit actually persisted the selected effect before consuming the payment item.

If the selected primary/secondary effect does not stick after `Beacon#update(true, true)`, the action is rejected and the payment remains in the snapshot instead of being eaten.

## Anvil invalid-book failsafe

Anvil result generation now tracks whether a real operation happened:

- damage repair
- compatible enchantment merge
- rename/change

If an enchanted book cannot apply to the target item and no other operation changes the result, Paper returns no result. This prevents consuming an incompatible book and returning the unchanged item.

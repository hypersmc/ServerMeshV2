# Beacon, Enchanting and Anvil Vanilla Indication/Compatibility Fix

This pass follows up on the first successful special-menu packet bridge. It does not reopen the deferred stonecutter issue.

## Enchanting table

The enchantment table was able to commit an enchantment, but the menu indication was still too generic. The old gateway/Paper state only pushed level requirement integers and used a placeholder enchantment id/level pair. This meant the client did not get a stable vanilla-style offer identity.

Changes:

- Paper now computes a deterministic visible enchantment offer per row.
- The workstation GUI data now includes:
  - `enchant_cost_0..2` for the vanilla level requirement text.
  - `enchant_lapis_cost_0..2` for the fixed row lapis costs of 1/2/3.
  - `enchant_key_0..2` for the displayed enchantment identity.
  - `enchant_level_0..2` for the displayed enchantment level.
- The gateway applies these through Minestom's typed `EnchantmentTableInventory` methods when available instead of only firing generic property packets.
- Taking an enchant now uses the same computed offer key/level that was shown to the user.
- Books enchant into enchanted books with stored enchantments instead of becoming unsafe regular enchanted items.

## Anvil enchanted books

The anvil could merge invalid enchanted-book contents into tools/weapons too permissively.

Changes:

- Gateway-originated enchanted books that arrive with regular enchantment data are normalized to Bukkit stored enchantments.
- Anvil merge now rejects enchantments that Bukkit says cannot apply to the target item.
- Anvil merge now checks conflicts against already-present enchantments before adding the incoming enchantment.
- If no compatible enchantment/repair/rename operation exists, no result is exposed, so books are not consumed for no-op or invalid merges.

## Beacon menu indication

Paper was accepting the beacon action and consuming payment, but the gateway menu was not updating the visible selected effect reliably.

Changes:

- Paper snapshot GUI data now includes both numeric beacon property ids and namespaced effect keys.
- The gateway applies beacon state through Minestom's typed `BeaconInventory` methods when available.
- Raw beacon window properties are still sent as a fallback.

## Still deferred

- Real player XP/level accounting is still a future player-state authority task.
- Real beacon effect application to the cross-shard/gateway player remains separate from getting the block menu state and payment contract correct.
- Stonecutter remains parked for a later deep workstation recipe-selection pass.

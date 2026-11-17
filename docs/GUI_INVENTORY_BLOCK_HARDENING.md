# GUI Inventory Block Hardening

Build: `ServerMeshV2-gui-inventory-block-hardening`

This pass keeps the GUI/block work focused on the important inventory-backed blocks from the `/servermeshpaper testblocks` grid. Lectern and the workstation-only visual shells remain future per-block bridges.

## Scope

Paper-backed inventory blocks now covered by the shared block-entity container contract:

- Chest / trapped chest / barrel
- Shulker boxes
- Furnace / blast furnace / smoker
- Brewing stand
- Hopper
- Dispenser / dropper
- Crafter

These still use ServerMesh's Paper-authoritative whole-inventory write-back contract instead of attempting to emulate every vanilla container packet locally in the gateway.

## Hardening added

### Special slot protection

Paper now validates special container updates before accepting gateway write-back:

- Furnace-family output slot is Paper-generated.
  - The gateway may clear the output slot when a player takes the result.
  - The gateway may leave the current output untouched.
  - The gateway may not place an arbitrary new item into the output slot.
- Brewing stand bottle slots only accept potion/bottle items.
- Brewing stand fuel slot only accepts blaze powder.

This prevents the generic mesh inventory bridge from letting clients place impossible items into server-generated or special-purpose slots.

### Live Paper-side delta events

The Paper adapter now publishes block-entity deltas for more inventory-changing events:

- Paper-side container click
- Paper-side container drag
- Paper-side container close
- furnace burn
- furnace start smelt
- furnace smelt
- brewing stand brew
- brewing stand fuel consume/add

This helps open gateway viewers refresh when a Paper-backed inventory block changes because of normal Paper simulation, not only because of a gateway write-back.

## Current known limits

- Furnace burn/cook progress bars are not streamed as window properties yet; this pass focuses on authoritative contents and slot safety.
- Brewing progress/fuel progress is not streamed as window properties yet.
- Crafter disabled-slot state is not bridged yet.
- Workstation blocks such as anvil/enchanting/loom/etc. are still read-only visual shells.
- Empty lectern currently still opens its placeholder shell and should be fixed in a later lectern-specific pass.

## Test steps

1. Run `/servermeshpaper testblocks x y z`.
2. Through the gateway, open each inventory-backed GUI block.
3. Move items around and close/reopen.
4. For furnace/blast/smoker:
   - Put valid input/fuel into input/fuel slots.
   - Confirm output cannot be manually overwritten with a random item.
   - Let Paper smelt if the shard chunk is ticking and verify output/content deltas refresh.
5. For brewing stand:
   - Confirm potion/bottle slots accept bottles/potions.
   - Confirm blaze powder fuel slot accepts blaze powder.
   - Confirm invalid bottle/fuel-slot items are rejected/refreshed.
6. Use two gateway players in the same block inventory and verify stale protection still works.
7. Restart Paper and verify contents persist.

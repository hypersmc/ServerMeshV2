# GUI Transaction Layer

This build rolls the special furnace/brewing shift-click handling back from scattered hotfixes into one deterministic transaction path.

## Scope

Handled by the transaction layer:

- Furnace, blast furnace, smoker shift-clicks.
- Brewing stand shift-clicks.
- Container top slot -> player inventory transfers.
- Player inventory/hotbar -> special container slot transfers.

Not changed in this pass:

- Lectern behavior.
- Workstation crafting logic.
- Dropped-item lifecycle.
- Full Paper-authoritative player inventory ownership.

## Why this exists

The previous special-GUI fixes mixed several slot systems:

- raw client/window slot ids
- Minestom open inventory slots
- Minestom player inventory slots
- Paper/Bukkit container slots

That made hotbar shift-clicks fragile and caused visible duplicate/ghost stacks.

The new path cancels only special-container shift-clicks and applies the transfer as one local transaction:

1. Resolve the clicked source slot.
2. Determine the destination slot role.
3. Insert into the destination.
4. Remove the exact moved amount from the source.
5. Send the resulting top container state to Paper.
6. Let Paper accept, reject, or refresh as authority.

This means source removal and destination insertion cannot be split across different event paths.

## Slot conversion

For open container windows, player slots are converted using Minestom's `PlayerInventoryUtils` when available:

- `convertWindowSlotToMinestomSlot(rawSlot, topInventorySize)`

A fallback conversion is kept for compatibility:

- raw player offsets `0..26` -> player inventory slots `9..35`
- raw player offsets `27..35` -> hotbar slots `0..8`

## Routing rules

### Furnace family

- Fuel items shift-click into slot `1`.
- Other items shift-click into slot `0`.
- Output slot `2` is Paper-generated and only moves out to the player.

### Brewing stand

- Potion/glass bottle items shift-click into slots `0..2`.
- Brewing ingredients shift-click into slot `3`.
- Blaze powder shift-clicks into slot `4`.

## Paper stale handling

Paper still rejects updates when the gateway's base content hash does not match the live container contents.

Progress-only revision changes no longer reject a content-matching update. This prevents furnace/brewing progress ticks from making normal item edits look stale when the actual slot contents have not changed.

## Expected test cases

- Shift-click coal from main inventory into furnace fuel.
- Shift-click coal from hotbar into furnace fuel.
- Shift-click smeltable item from main inventory into furnace input.
- Shift-click smeltable item from hotbar into furnace input.
- Shift-click coal/item back out of furnace slots.
- Confirm no duplicate visual stacks remain.
- Confirm Paper restart keeps real contents.
- Repeat equivalent tests for brewing stand bottles, ingredients, and blaze powder.

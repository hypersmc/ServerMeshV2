# Crafter Disabled Slot State

This checkpoint adds the crafter disabled/toggled slot function as real Paper-authoritative GUI state.

## Why this needed a proper path

The crafter is not just a 3x3 storage inventory with a preview. Vanilla crafters have ten menu data
entries:

- data ids `0..8`: whether each matrix slot is disabled (`1`) or enabled (`0`)
- data id `9`: whether the crafter is triggered/powered

The result preview is still a separate client-only raw slot (`45`), while storage remains logical slots
`0..8`.

## New contract

`BlockEntityGuiState` now includes:

- `crafterDisabledSlotsMask`
- `crafterTriggered`

The disabled mask participates in the authoritative container state hash. The triggered flag does not,
because redstone can change it while a player is editing and it should not make unrelated item edits stale.

`BlockEntityUpdateRequest` now carries `guiState` so the gateway can submit crafter slot toggles through the
same transaction/ACK/stale-state flow as item contents.

## Gateway behavior

- Opening a crafter sends window-property data for disabled slots and powered state.
- Clicking an empty crafter matrix slot with an empty cursor toggles the disabled state locally and sends a
  Paper-authoritative container transaction.
- Disabled slots reject direct item placement locally.
- Shift-click into a crafter now routes only into enabled slots.
- The crafter preview remains Paper-generated and still uses raw protocol slot `45`.

## Paper behavior

- Crafter snapshots export disabled slots through `BlockEntityGuiState`.
- Crafter updates apply the requested disabled-slot mask to the real Paper `Crafter` block state.
- Paper validation rejects attempts to write items into disabled crafter slots.
- Recipe preview already ignores disabled slots because it builds the crafting matrix from Paper state.

## Manual tests

1. Open crafter through the gateway.
2. Click an empty slot; it should visually disable.
3. Click it again; it should re-enable.
4. Try placing an item into a disabled slot; it should reject/refresh.
5. Shift-click items into the crafter; disabled slots should be skipped.
6. Confirm the preview updates after disabling/enabling slots that affect a valid recipe.
7. Power the crafter and confirm output still works.

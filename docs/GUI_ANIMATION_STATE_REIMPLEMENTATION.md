# GUI Animation State Reimplementation

This pass moves furnace/brewing GUI progress out of ad-hoc container slot code and into the same Paper-authoritative snapshot flow as container contents.

## New protocol field

`BlockEntitySnapshot` now carries `BlockEntityGuiState`.

The state is intentionally separate from item contents:

- item slots are transaction/content state
- GUI properties are display state

That separation keeps furnace flames, cook arrows, and brewing progress from being treated as inventory edits.

## Supported animated Paper-backed containers

The gateway now applies vanilla window property packets for:

- furnace
- blast furnace
- smoker
- brewing stand

The mapped Minestom/vanilla properties are:

- `FURNACE_FIRE_ICON`
- `FURNACE_MAXIMUM_FUEL_BURN_TIME`
- `FURNACE_PROGRESS_ARROW`
- `FURNACE_MAXIMUM_PROGRESS`
- `BREWING_STAND_BREW_TIME`
- `BREWING_STAND_FUEL_TIME`

## Gateway structure

New classes:

- `AnimatedContainerInventory`
- `ContainerGuiAnimationApplier`

`AnimatedContainerInventory` is the only class that exposes Minestom's protected `sendProperty` API.
`ContainerGuiAnimationApplier` is the only class that maps Paper snapshot GUI state to Minestom inventory properties.

`BlockInteractionRouter` still owns session routing for now, but it no longer directly knows the property ids for furnace/brewing animations.

## Refresh model

Open animated containers are polled through the normal Paper block-entity endpoint about every 200 ms.

This means animation state still updates even when Paper does not emit a separate inventory item change event every tick.
The poll is skipped while the viewer has a local item transaction in flight so progress refreshes do not overwrite an uncommitted item transaction.

## Paper side

The Paper adapter now extracts GUI state directly from block state snapshots:

- furnace burn time
- remembered/estimated max fuel burn time
- furnace cook time
- furnace cook total
- brewing time
- brewing fuel level
- brewing recipe time for diagnostics/future use

`FurnaceBurnEvent` records the authoritative max burn time for the current fuel cycle. If the gateway asks for a snapshot after a restart or without seeing the burn event, the adapter estimates common vanilla fuel times as a fallback.

## Manual test checklist

1. Put coal + smeltable item into furnace through the gateway.
2. Confirm flame and arrow animate while the GUI stays open.
3. Repeat with smoker and blast furnace.
4. Put blaze powder, water bottles, and nether wart into brewing stand.
5. Confirm brew progress is not visually instant and fuel updates.
6. Keep two players in the same furnace/brewing GUI and confirm both see progress.
7. Shift-click while progress is updating and confirm no duplicate/rollback regressions.

# Persistent Container Deterministic Shift-Click Pass

## Summary

After the transient workstation shift-click pass, persistent Paper-backed block-entity GUIs were still relying on Minestom's local shift-click prediction for normal containers. That could still create the same class of client-side fake movement seen earlier in the crafting table: temporary duplicate stacks, stale top-inventory state, or a local move racing the Paper-authoritative write-back.

This pass expands `ContainerShiftTransactionHandler` so every ServerMesh `ContainerSession` now owns shift-click movement deterministically.

## Covered GUI blocks

The handler now covers Paper-backed persistent container sessions including:

- chests and trapped chests
- barrels
- shulker boxes
- ender chests
- hoppers
- droppers
- dispensers
- furnace, blast furnace, smoker
- brewing stand
- crafter

Transient workstation windows are still handled by `WorkstationShiftTransactionHandler`.

## Behavior

For every Paper-backed container shift-click:

1. ServerMesh cancels Minestom's local shift-click transaction.
2. If the source is a player inventory slot, ServerMesh proves the actual player slot before moving anything.
3. ServerMesh applies one local preview move into the correct top-inventory destination slots.
4. The router sends the resulting top-inventory state to Paper using the existing container sync path.
5. Paper remains authoritative and can accept, reject, or refresh stale state.

## Slot routing

Special containers still keep explicit vanilla-style routing:

- Furnace-family blocks route fuel-like items to slot `1` and other items to slot `0`.
- Brewing stands route bottles to `0..2`, ingredients to `3`, and blaze powder to `4`.
- Crafters route into non-disabled storage slots `0..8` and never into the read-only preview.

Plain rectangular containers use the writable storage range from `BlockEntityContainerSlots.storageSize(...)`.

## Notes

This pass only changes shift-click item movement/prediction. It does not change Paper-side persistence or block data contracts.

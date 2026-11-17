# Crafter Disabled Slots Block Data Persistence

## Status

Crafter disabled-slot state is stored by vanilla as a block-entity int array named `disabled_slots`.

Observed examples:

```text
# no disabled slots
disabled_slots: [I;]

# top-left slot disabled
disabled_slots: [I; 0]
```

## Current implementation

ServerMesh now persists disabled slots through Paper's typed `Crafter` `BlockState` API instead of dispatching vanilla `/data modify` commands.

The Paper adapter:

1. Converts `BlockEntityGuiState.crafterDisabledSlotsMask` into per-slot `Crafter#setSlotDisabled(slot, disabled)` calls.
2. Calls `crafter.update(true, false)`.
3. Verifies the resulting state through `Crafter#isSlotDisabled(slot)`.
4. Caches the last applied mask by block position so repeated gateway updates do not rewrite unchanged state.

This is intentionally quieter than the earlier command-based persistence path. The earlier `/data modify block ... disabled_slots ...` path worked, but it produced Paper console feedback such as `Modified block data of ...` on normal updates.

## Test notes

Manual test through the gateway:

1. Open a crafter.
2. Toggle the top-left slot disabled.
3. Run `/data get block <x> <y> <z>` directly on Paper.
4. Confirm `disabled_slots: [I; 0]`.
5. Toggle it back on.
6. Confirm `disabled_slots: [I;]`.
7. Confirm the Paper console does not spam `Modified block data of ...` during these toggles.

## Paper API boolean inversion note

After moving away from `/data` commands, manual testing showed Paper's typed `Crafter#setSlotDisabled(slot, value)` write boolean is inverted relative to the observed vanilla `disabled_slots` field in this runtime. ServerMesh therefore inverts the write boolean and verifies the final mask using the current block state. See `CRAFTER_PAPER_SET_SLOT_DISABLED_INVERSION_FIX.md`.

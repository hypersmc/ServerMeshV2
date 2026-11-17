# Crafter Paper setSlotDisabled inversion fix

The first quiet crafter persistence pass replaced `/data modify block ... disabled_slots ...` with Paper's typed `Crafter#setSlotDisabled(...)` API to avoid console command feedback spam.

Manual testing showed the typed write boolean is inverted on the tested Paper 1.21.x build:

- requestedMask `256` produced actualMask `255`
- requestedMask `223` produced actualMask `288`

Those actual masks are the 9-slot complement of the requested mask, meaning the write boolean had to be inverted before calling `setSlotDisabled`.

ServerMesh now still reads crafter state through Paper's current block state (`isSlotDisabled`) and verifies the resulting mask, but writes `!disabled` into `setSlotDisabled(...)` so the persisted vanilla `disabled_slots` data matches the gateway's requested mask.

This keeps crafter persistence quiet without returning to vanilla `/data` commands that spam Paper's console.

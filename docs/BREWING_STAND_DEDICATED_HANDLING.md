# Brewing Stand Dedicated Handling

This pass stops treating brewing stands as a furnace-like animated container.

## Why brewing stands are special

A furnace has a clear input/fuel/output shape. The output slot is Paper-produced and can be protected as an output-only slot.

A brewing stand does not work that way:

- slots `0..2` are bottle slots and are both input and result slots
- slot `3` is the ingredient slot
- slot `4` is blaze-powder fuel
- there is no dedicated output slot
- the brew timer, fuel level, and potion item metadata belong to the same live processor

Because of that, brewing stands now have their own slot/rule class instead of being folded into generic special-GUI logic.

## Gateway changes

Added:

- `com.servermesh.gateway.inventory.BrewingStandRules`

Moved brewing-specific shift-click routing out of `SpecialGuiRules`:

- blaze powder shift-click prefers slot `4`
- potion/glass bottle items shift-click into slots `0..2`
- brewing ingredients shift-click into slot `3`

The furnace output-slot guard remains furnace-only. Brewing bottle slots are intentionally not treated as output-only slots because vanilla uses the same bottle slots for both inputs and brewed results.

## Paper adapter changes

Paper-side container updates now handle brewing stands as live processors:

- the current brew time, fuel level, and recipe brew time are captured before a gateway inventory replacement
- slots are updated slot-by-slot instead of clearing the whole inventory first
- the brewing processor state is restored afterwards

This avoids aborting/resetting the brew cycle when the gateway sends an authoritative inventory update while the brewing stand is active.

Paper validation also now checks the ingredient slot explicitly:

- bottle slots only accept bottles/potion items
- ingredient slot only accepts brewing ingredients
- fuel slot only accepts blaze powder

## Event/sync changes

`BrewEvent` and `BrewingStandFuelEvent` now emit immediate plus delayed block-entity deltas. This gives Paper a chance to settle the result/fuel state before the gateway pushes the final visible snapshot to viewers.

## Manual test checklist

1. Put blaze powder into the brewing stand through the gateway.
2. Put three water bottles into slots `0..2`.
3. Put nether wart into slot `3`.
4. Confirm progress animates instead of appearing instant.
5. Confirm the bottle slots remain usable as result slots after brewing finishes.
6. Shift-click bottles, blaze powder, and ingredients from both main inventory and hotbar.
7. Confirm furnace/smoker/blast furnace behavior did not change.

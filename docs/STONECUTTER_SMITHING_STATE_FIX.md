# Stonecutter and Smithing State Fix

This pass fixes two issues found after the workstation GUI pass.

## Stonecutter

The stonecutter is not a normal two-slot inventory. The input and output slots are
ordinary window slots, but the option grid is rebuilt by the vanilla client from
recipe declaration state when the input slot changes.

The previous bridge registered Paper-discovered stonecutter recipes after the
player had already put an item in the input slot. That meant the client evaluated
the first input change against an empty recipe table. Removing and re-adding the
input triggered a second client rebuild and made the options appear.

The bridge now:

- tracks the current Paper recipe option signature per workstation session;
- re-sends declare-recipes and recipe-book data when a new option set appears;
- forces a client-side input-slot re-evaluation without changing authoritative
  storage by sending slot 0 as air and then immediately restoring the real input;
- supports both visible option indexes and recipe-book display ids when mapping
  `ClientClickWindowButtonPacket` back to a Paper recipe key;
- explicitly refreshes the stonecutter result slot after applying the Paper
  selected recipe response.

Paper still owns the recipe list, selected result, and input consumption. The
gateway only bridges the vanilla client option-grid protocol.

## Smithing

Smithing trim results are the same material as the input armor. The trim itself
is item component/meta data. A material-only bridge makes the preview look wrong
or incomplete.

This pass adds `ArmorTrimItemData`, a small shared structured item-data contract
carrying:

- `trim_pattern=minecraft:<pattern>`
- `trim_material=minecraft:<material>`

Paper now exports and imports armor trim metadata through that contract, and the
gateway applies it to Minestom item stacks with the `TRIM` data component. This
keeps the smithing result preview and taken result visually aligned with the
actual Paper result instead of relying on item material alone.

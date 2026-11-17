# Stonecutter VarInt Button Id Fix

This pass corrects the stonecutter selection packet handling added in the sticky-selection hotfix.

## Problem

The previous compile hotfix normalized `ClientClickWindowButtonPacket.windowId()` and
`buttonId()` with `& 0xFF`. That avoided a `Byte.toUnsignedInt(...)` compile error, but it also
truncated Minestom's actual integer packet values to one byte.

For modern Minestom/Minecraft protocol handling, click-container-button ids are integer/VarInt
values. Stonecutter recipe/display ids can grow beyond 255 after the gateway registers enough
runtime Paper-discovered recipe displays. Masking them back to `0..255` can map the click to the
wrong visible option, often making the menu look like it keeps forcing the first/default recipe.

## Fix

- Compare `packet.windowId()` directly with the open inventory window id.
- Pass `packet.buttonId()` through unchanged to the stonecutter selection bridge.
- Keep the existing local selected-recipe state model:
  - selection updates the gateway preview immediately from the Paper-provided option list,
  - Paper remains authoritative for option generation and input consumption when the result is taken,
  - stale Paper evaluate snapshots do not overwrite a still-valid local selection.

## Manual verification target

Open a stonecutter through the gateway, insert an input with multiple outputs, and select several
non-first options. The output preview should change immediately for each selected option, and taking
the result should consume one input and return the selected Paper recipe result.

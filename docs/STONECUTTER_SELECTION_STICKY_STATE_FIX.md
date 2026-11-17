# Stonecutter Selection Sticky State Fix

This pass fixes the remaining stonecutter issue where the option grid appeared, but selecting a
non-default recipe did not keep/update the output.

## Root cause

The gateway was still vulnerable to two stonecutter protocol/state problems:

1. `ClientClickWindowButtonPacket.buttonId()` is a byte-backed protocol value. When the client sends
a recipe-display id above 127, reading it as a signed value can make the button id negative. That
causes the gateway to reject the click and refresh from Paper's default snapshot, which looks like
the first recipe keeps being forced.

2. Paper evaluation snapshots legitimately default to the first stonecutter recipe when they are not
processing a take-result transaction. That default must not overwrite a still-valid local menu
selection. The selected recipe is menu state until the player takes the output; only the take-result
transaction needs to be authoritative on Paper.

## Fix

- Treat stonecutter window id and button id as unsigned protocol bytes before comparing/mapping.
- Make recipe-display id mapping more robust by extracting numeric ids from both keys and values of
Minestom's recipe-book entry map.
- Force Minestom's recipe declaration cache to rebuild before taking the before/after id diff for a
new Paper-discovered recipe.
- Keep a valid locally selected recipe over Paper's default selected recipe while the current input
option set still contains it.

## Behavior contract

- Paper remains authoritative for which recipes exist and for consuming input when the result is
taken.
- The gateway owns transient stonecutter menu selection state.
- Paper's default first recipe is only used when there is no valid local selection.

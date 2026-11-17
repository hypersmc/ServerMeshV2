# Stonecutter Options Authoritative Pass

This pass fixes the remaining non-read-only behavior in the current workstation row where the stonecutter accepted input but did not show the selectable cut options.

## Problem

The earlier workstation pass treated stonecutters like a simple one-result workstation. That is not enough for the vanilla stonecutter UI:

- the server must provide a list of available stonecutting recipe displays,
- the client sends a window-button packet when the player selects one option,
- the selected option is tracked as window/property state,
- taking the result must still be Paper-authoritative.

Without the option-list path, the gateway can compute a result internally but the player sees no recipe buttons.

## New data contract

`WorkstationSnapshot` now includes:

- `selectedRecipeKey`
- `recipeOptions`

Each option is a `WorkstationRecipeOption` containing:

- option index
- Paper recipe key
- one-count input item
- result item snapshot

Paper remains the source of truth for which recipes exist and which result belongs to each option.

## Gateway behavior

The new `StonecutterRecipeBridge` owns the Minestom/client protocol part:

- registers missing stonecutter recipe displays with Minestom's recipe manager,
- resends recipe data when new recipe displays are registered,
- sends the selected stonecutter recipe property,
- handles `ClientClickWindowButtonPacket` for recipe button selection,
- maps button id back to the Paper recipe key,
- asks Paper to re-evaluate the workstation with that selected recipe.

The visible result slot is still populated through the normal workstation snapshot flow. The gateway does not invent the result.

## Paper behavior

Paper now enumerates all matching `StonecuttingRecipe` instances for the current input item.

On evaluate:

1. Paper returns all options.
2. Paper chooses the requested selected recipe key if valid.
3. If no selected key was requested, Paper selects the first stable sorted option.
4. The snapshot returns the selected recipe key plus result preview.

On take-result:

1. Paper validates the selected recipe still matches the input.
2. Paper consumes one input item.
3. Paper returns the taken result and the next preview/options.

## Smithing note

Smithing is still Paper-authoritative, but it requires a valid modern smithing recipe. In 1.20+ style smithing, many tests require the template slot too, not only base + addition. If smithing still shows no result with a known valid full recipe, handle it as its own dedicated smithing pass instead of extending stonecutter logic.

## Lower-priority blocks

Cartography and grindstone remain part of the workstation flow, but they are harder to verify until we have good test items/maps. They should be revisited with proper generated test items instead of guessed manual tests.

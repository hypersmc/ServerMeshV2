# Stonecutter and Smithing Authoritative Preview Fix

This pass fixes the two workstation failures from the next-row GUI test:

- Stonecutter showed a Paper-selected output preview, but the option list stayed empty.
- Smithing table accepted template/base/addition input, but valid trim-style recipes did not show an output.

## Stonecutter

The stonecutter is not a normal input/output GUI. The client renders the center option grid from the recipe declaration protocol, then reports the selected option by window button id.

The previous bridge discovered Paper stonecutting recipes and registered Minestom `RecipeDisplay.Stonecutter` objects, but the local runtime recipe did not expose a recipe-book category. In the Minestom recipe manager used by this project, stonecutter displays are collected from recipe-book entries while building the declare-recipes packet. Without a category, the recipe was registered but never emitted into the declare-recipes stonecutter list, so the client had no option grid to render.

The fix:

- `MeshStonecutterRecipe.recipeBookCategory()` now returns `RecipeBookCategory.STONECUTTER`.
- Before resending recipe data to an already-connected player, the gateway invalidates Minestom's cached declare-recipes packet. These stonecutter recipes are discovered at runtime from Paper, after login, so a stale cached declaration would otherwise still omit them.

Paper remains authoritative for:

- which stonecutter recipes exist for the input,
- which selected recipe key is valid,
- result preview,
- input consumption when the result is taken.

The gateway only bridges the protocol recipe list and button selection.

## Smithing

Modern smithing is split into transform recipes and trim recipes. Transform recipes have a static output item, but trim recipes produce a copy of the base armor with trim metadata from the selected pattern/material. Treating all smithing recipes as only `recipe.getResult()` misses trim outputs on Paper builds where the trim result is dynamic.

The fix:

- Smithing evaluation now routes result creation through `smithingResultForRecipe(...)`.
- `SmithingTransformRecipe` and other static smithing recipes still use `recipe.getResult()`.
- `SmithingTrimRecipe` now builds the result from the base armor item and applies an `ArmorTrim` using:
  - the recipe's trim pattern,
  - the addition slot's trim material mapping.

Supported vanilla trim material additions include:

- amethyst shard
- copper ingot
- diamond
- emerald
- gold ingot
- iron ingot
- lapis lazuli
- netherite ingot
- quartz
- redstone
- resin brick

This keeps smithing output generation Paper-side and does not invent client-only results in the gateway.

## Test focus

- Stonecutter with stone/cobblestone/deepslate should populate the center recipe list, not just the result preview.
- Selecting different stonecutter options should update the Paper-selected output.
- Smithing trim recipe: template + armor + redstone/diamond/etc. should show an armor output.
- Smithing transform recipe: netherite upgrade template + diamond gear + netherite ingot should show netherite gear.

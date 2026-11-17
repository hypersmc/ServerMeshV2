# Workstation Authoritative GUI Pass

This pass removes the read-only visual-shell handling for the next workstation row:

- crafting table
- stonecutter
- smithing table
- cartography table
- grindstone

These blocks are not normal block-entity containers. They do not persist an inventory at the block position the way chests, barrels, furnaces, brewing stands or crafters do. They are per-player transient work windows. Treating them as read-only fake GUIs was safe, but it meant the gateway could not behave like normal Minecraft.

## New model

A new shared workstation protocol was added under `com.servermesh.common.workstation`:

- `WorkstationActionRequest`
- `WorkstationActionResponse`
- `WorkstationSnapshot`

The gateway owns the transient Minestom window and sends input-slot state to the owning Paper shard. Paper evaluates the recipe/result and returns an authoritative snapshot. Result clicks are routed as transactions: Paper consumes the inputs and returns the result item to give to the player.

## Gateway structure

New gateway inventory classes:

- `WorkstationDefinition`
- `WorkstationSession`
- `WorkstationSnapshotCodec`

`BlockInteractionRouter` now separates three GUI families:

1. Paper-backed block entity containers, such as chests/furnaces/brewing/crafters.
2. Paper-authoritative transient workstations, such as crafting/stonecutting/smithing/cartography/grindstone.
3. Remaining visual-only shells, such as loom/anvil/enchanting/beacon until they get their own pass.

## Paper behavior

The Paper adapter now exposes `/workstation/action` through HTTP and persistent request/reply transport.

Paper-side workstation evaluation currently covers:

- crafting table: uses Paper/Bukkit crafting result APIs and resulting matrix when taking output
- stonecutter: resolves `StonecuttingRecipe` from Paper recipes
- smithing table: resolves Paper smithing recipes and consumes template/base/addition
- cartography table: handles common filled-map + paper/map/glass-pane transactions
- grindstone: handles basic repair/disenchant-style output and clears inputs on take

The important architectural point is that the gateway no longer invents workstation results by itself. Workstation slots are now mutable through a transaction path, and result slots are protected/read-only display slots.

## Known follow-up

Stonecutter recipe selection is still conservative: the protocol carries a selected recipe key, but the gateway does not yet translate the client stonecutter selection packet into that key. The default Paper-selected result is the first matching recipe. This should be tightened in a later recipe-book/selection pass.

Cartography and grindstone have real transaction paths now, but their deeper vanilla metadata behavior should be revisited when map metadata and XP/repair-cost behavior become a milestone.

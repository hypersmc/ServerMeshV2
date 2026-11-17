# Paper Adapter Plugin Refactor Phase A

## Purpose

`ServerMeshPaperAdapterPlugin` had grown into a very large 6k+ line class that mixed lifecycle, HTTP routing, test harness setup, workstation simulation, block mutation handling, item codec logic, and low-level block-data command dispatch.

This pass splits the highest-churn systems out of the core plugin without intentionally changing runtime behavior.

## New package layout

### `com.servermesh.paper.command`

- `TestBlocksCommand`

Owns the `/servermeshpaper testblocks` harness. The core plugin still handles the top-level command entrypoint, reload, clear-cache, and status output, but the large test block/grid builder no longer lives in the plugin class.

### `com.servermesh.paper.workstation`

- `WorkstationActionService`

Owns Paper-authoritative transient workstation/menu behavior:

- crafting table
- stonecutter
- smithing table
- cartography table
- grindstone
- beacon
- enchanting table
- anvil
- loom

The service keeps the existing beacon behavior/persistence fixes and stonecutter local-button authority fix. The core plugin delegates `/workstation/action` requests to this service.

### `com.servermesh.paper.block`

- `BlockMutationService`

Owns gateway-originated block placement, breaking, and interaction mutations, including multiblock placement/interactions for doors, beds, and bisected blocks.

### `com.servermesh.paper.blockdata`

- `PaperBlockDataCommandDispatcher`

Owns the low-level vanilla `/data` command fallback path used for block-entity data that needs exact vanilla persistence. This keeps command-feedback suppression and the data-command fallback isolated from the main plugin.

### `com.servermesh.paper.item`

- `PaperItemStackCodec`

Owns Paper `ItemStack` <-> ServerMesh wire data conversion, including structured metadata for:

- potion contents
- armor trims
- banner patterns
- enchantments
- stored enchantments

It also owns common material/entity key conversion helpers used by the adapter.

## Core plugin after this split

`ServerMeshPaperAdapterPlugin` is now primarily responsible for:

- Bukkit plugin lifecycle
- config loading
- HTTP operation routing
- chunk snapshot/cache management
- block-entity snapshot/update flow that still needs a later split
- live delta/event scheduling
- entity/player authority flow

Line count changed from roughly 6.3k lines to roughly 2.6k lines in the core plugin class.

## Behavior notes

This was intended as a structural refactor, not a behavior change. Existing known-good behavior should remain intact:

- beacon effect decode/persistence
- beacon logs disabled by default
- stonecutter selection/output update
- crafter disabled-slot persistence without console command spam
- item metadata contracts for brewing/potions, smithing trims, banner data, and enchantments

## Remaining cleanup candidates

The next safe structural passes are:

1. Split block-entity snapshot/update flow into a `com.servermesh.paper.blockentity` service.
2. Split live delta/event scheduling into a `com.servermesh.paper.delta` service.
3. Split player/entity authority and streaming into `com.servermesh.paper.player` and `com.servermesh.paper.entity` services.
4. Split workstation internals further into per-workstation handlers once this phase is confirmed stable in runtime testing.

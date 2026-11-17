# Paper Adapter Refactor Phase A Compile Fix

This hotfix addresses compile errors introduced by the first Paper adapter plugin split.

## Fixed extraction dependencies

`TestBlocksCommand` now receives the plugin instance and the callbacks it still needs from `ServerMeshPaperAdapterPlugin`:

- chunk dirty marking
- block-entity revision bumping
- block-entity snapshot generation
- block-entity delta sequence allocation

It also owns local copies of the block-data helpers needed by the test block harness, including the Paper-safe `Rotatable` handling that avoids `Rotatable#getFaces()`.

## Fixed workstation service dependencies

`WorkstationActionService` now receives a revision sequence supplier and includes local helper/imports required by extracted crafting/enchanting/anvil logic.

## Fixed block mutation service dependencies

`BlockMutationService` now receives a block-entity delta sequence supplier and schedules delayed tasks with the real plugin instance instead of the service object.

## Fixed block-data command dispatcher dependencies

`PaperBlockDataCommandDispatcher` now owns its dimension-key fallback and debug logging helpers instead of referencing private plugin methods.

## Plugin compatibility helper

`ServerMeshPaperAdapterPlugin` keeps a small `blockDataKey(...)` helper because chunk/live-delta code still uses it after the Phase A extraction.

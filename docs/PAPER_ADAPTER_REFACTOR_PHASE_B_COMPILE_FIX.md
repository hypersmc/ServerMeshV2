# Paper Adapter Refactor Phase B Compile Fix

This hotfix keeps the Phase B Paper adapter split and resolves compile issues found when building locally after the HTTP/chunk/block-entity extraction.

## Fixed wiring

- `WorkstationActionService` now receives `PaperBlockDataCommandDispatcher::dispatchSilentBlockDataCommand` directly instead of referencing a removed plugin wrapper method.
- `PaperBlockEntityService` now receives the live block-entity delta publisher, delta sequence supplier, and delayed refresh schedulers it needs after moving update logic out of the plugin.
- Remaining plugin container-close helpers delegate container material checks to `PaperBlockEntityService` instead of calling a helper that was moved.

## Fixed imports and dependencies

- Added missing `IOException` import to `PaperBlockEntityService` for ender chest persistence.
- Added missing `BlockEntityDelta` import to `PaperBlockEntityService` for live delta publication.
- Added the small callback interfaces needed by `PaperBlockEntityService` so it does not need to depend on the whole plugin class.

## Refactor direction

The main plugin is still larger than the desired final state. It should continue shrinking by extracting:

1. event listeners into `com.servermesh.paper.event`,
2. entity streaming/interactions into `com.servermesh.paper.entity`,
3. player authority/input into `com.servermesh.paper.player`,
4. persistent transport/status wiring into a runtime/transport service,
5. service construction into a registry/composition root.

A very small 50-200 line plugin class is possible eventually, but only after the plugin becomes almost entirely lifecycle and service-registry wiring. The safer near-term target is to get it below 500 lines while keeping compile/test stability after each phase.

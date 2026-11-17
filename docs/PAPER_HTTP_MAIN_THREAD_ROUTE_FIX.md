# Paper HTTP Main Thread Route Fix

## Problem

After the Paper adapter refactor, some HTTP route calls invoked Bukkit/Paper world APIs directly from the `servermesh-paper-http` worker thread. Paper correctly rejected this with AsyncCatcher, for example:

```text
IllegalStateException: Asynchronous getNearbyEntities!
```

The first observed failure was `POST /entities/near`, where `PaperEntityService.entitiesNear(...)` called `World#getNearbyEntities(...)` from the HTTP thread.

## Fix

`PaperNodeActionService` now treats HTTP route entrypoints that touch Bukkit/Paper state as main-thread actions.

The following action methods now wrap their service calls with the existing plugin sync runner:

- `blockEntity`
- `updateBlockEntity`
- `workstationAction`
- `mutateBlock`
- `entitiesNear`
- `interactEntity`
- `importEntity`
- `exportEntity`
- `playersNear`
- `damagePlayer`
- `respawnPlayer`

The sync runner is backed by `Bukkit.getScheduler().callSyncMethod(...)` when called off-thread, and executes immediately when already on the primary server thread.

## Notes

Persistent transport requests already wrapped several of these paths. This fix makes the direct HTTP routes follow the same rule, so route behavior is consistent no matter whether a request arrives through HTTP or the persistent transport path.

This is intentionally centralized in `PaperNodeActionService` so domain services such as `PaperEntityService` can assume they are called on the correct thread for route-driven actions.

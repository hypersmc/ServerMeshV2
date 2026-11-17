# Paper adapter plugin refactor phase B

This pass continues reducing `ServerMeshPaperAdapterPlugin` into lifecycle/wiring code instead of one oversized implementation class.

## New services

### `com.servermesh.paper.blockentity.PaperBlockEntityService`

Owns Paper-backed block entity/container state:

- block entity reads and updates
- ender chest per-player storage
- container inventory replacement
- brewing stand state preservation
- crafter disabled-slot state and quiet Paper typed persistence
- block entity revision tracking
- container content hashes and validation
- block entity snapshots for chunk snapshots and live deltas

The plugin now delegates `blockEntity`, `updateBlockEntity`, `blockEntitySnapshot`, `bumpBlockEntityRevision`, and `removeBlockEntityRevision` into this service.

### `com.servermesh.paper.chunk.PaperChunkSnapshotService`

Owns Paper chunk snapshot building and cache state:

- chunk snapshot generation
- non-air block serialization
- block entity snapshot inclusion
- cache hit/miss counters
- dirty invalidation
- manual clear-cache behavior

The plugin now delegates `makeChunkSnapshot`, `markChunkDirty`, and `clearChunkCache` into this service.

### `com.servermesh.paper.http.PaperHttpRouteRegistrar`

Owns HTTP endpoint registration for the node API:

- health/debug routes
- chunk/prewarm routes
- block/block-entity/workstation routes
- entity routes
- player authority/input routes
- old compatibility authority routes

The plugin implements the registrar `Actions` interface, so route glue no longer lives in `startHttpApi`.

## Cleanup

Root-level temporary compiler argument files are no longer included in returned zips:

```text
javac.*.args
```

A `.gitignore` was added for these and other local build/IDE artifacts.

## Current shape

After phase A and phase B, `ServerMeshPaperAdapterPlugin` is down from over 6k lines to roughly 1.6k lines. It still contains lifecycle, transport, player/entity authority, live delta scheduling, and some event glue. Good future split targets are:

- `com.servermesh.paper.entity` for entity snapshot/delta/import/export handling
- `com.servermesh.paper.player` for player authority/shadow/input/respawn handling
- `com.servermesh.paper.event` for Paper listener classes and live-delta scheduling
- a small runtime/service registry for wiring shared services cleanly

## Behavior intent

This is intended as a structural refactor only. It should preserve the known-good behavior from the crafter disabled-slot and stonecutter/beacon fixes.

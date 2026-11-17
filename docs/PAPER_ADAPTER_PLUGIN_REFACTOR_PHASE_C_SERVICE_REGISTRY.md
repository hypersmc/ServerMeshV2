# Paper adapter plugin refactor phase C service registry

Phase C continues the Paper adapter split so `ServerMeshPaperAdapterPlugin` is close to a composition root instead of a behavior dump.

## Main file size

`ServerMeshPaperAdapterPlugin.java` is now about 390 lines in this zip.

## New extracted services

### `com.servermesh.paper.player.PaperPlayerAuthorityService`

Owns mesh player authority state:

- authoritative/prepared/shadow player maps
- input frame sequencing
- player damage and respawn state
- player-near queries
- debug snapshots
- compatibility promote/demote routes

### `com.servermesh.paper.entity.PaperEntityService`

Owns Paper entity state and mesh entity deltas:

- entity snapshot serialization
- live entity delta stream
- item spawn/item pickup deltas
- entity import/export
- entity interaction routing
- nearby item refresh after dispenser/dropper/physics activity

### `com.servermesh.paper.live.PaperLiveDeltaService`

Owns live delta publishing and scheduling:

- block delta sequence
- block-entity delta sequence
- block delta publishing
- block-entity delta publishing
- container inventory refresh scheduling
- brewing/crafter settled refresh scheduling
- physics resync scheduling

### `com.servermesh.paper.event.PaperWorldEventListener`

Owns Bukkit event handlers:

- block place/break
- item spawn
- signs
- inventory click/drag/close
- furnaces/brewing
- dispenser/dropper updates
- redstone/crafter updates
- entity-change-block and fluid block-from-to events

### `com.servermesh.paper.http.PaperNodeActionService`

Owns node API action dispatch:

- HTTP route action implementation
- persistent-transport request switch
- health payload
- status snapshot
- route delegates to block/entity/player/workstation/chunk services

## Current plugin responsibilities

`ServerMeshPaperAdapterPlugin` now mostly handles:

- plugin lifecycle
- config reload
- service construction/wiring
- HTTP server start/stop
- persistent transport start/stop
- `/servermeshpaper` command shell
- simulation chunk ticket bookkeeping

## Behavior intent

This is intended as a structural refactor only. No feature behavior should intentionally change.

Regression targets after compile:

1. Paper plugin loads.
2. Gateway chunk snapshots still work.
3. Block place/break deltas still publish.
4. Entity/item deltas still publish.
5. Crafter disabled slots still persist.
6. Stonecutter output selection still works.
7. Beacon effect persistence still works.
8. `/servermeshpaper testblocks` still works.

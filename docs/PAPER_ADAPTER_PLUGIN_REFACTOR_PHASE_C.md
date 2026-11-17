# Paper adapter plugin refactor phase C

Phase C continues shrinking `ServerMeshPaperAdapterPlugin` into a lifecycle/composition root.

## New packages/classes

- `com.servermesh.paper.player.PaperPlayerAuthorityService`
  - owns mesh player authority, prepared/shadow state, input frames, damage, respawn, debug snapshots, and compatibility promote/demote routes.

- `com.servermesh.paper.entity.PaperEntityService`
  - owns Paper entity snapshots, live entity deltas, dropped item deltas, entity import/export, and entity interaction routing.

- `com.servermesh.paper.live.PaperLiveDeltaService`
  - owns live block delta and block-entity delta publishing/scheduling.
  - owns block delta sequence counters previously kept in the plugin.
  - centralizes physics resync, brewing/crafter settled refreshes, container refreshes, and block data key generation.

- `com.servermesh.paper.event.PaperWorldEventListener`
  - owns Bukkit event handlers that mirror Paper world/container/entity changes back to the gateway.

## Plugin role after phase C

`ServerMeshPaperAdapterPlugin` is now about 839 lines in this zip. It primarily handles:

- Bukkit plugin lifecycle
- config reload
- service construction/wiring
- HTTP and persistent transport operation dispatch
- chunk ticket cleanup
- thin route delegation

## Behavior intent

This phase is intended as a structural refactor only. Existing behavior should remain unchanged:

- crafter disabled-slot persistence
- stonecutter selected output
- beacon effect persistence
- live block/entity deltas
- block placement/breaking
- testblocks command

## Packaging cleanup

Temporary compiler arg files are still excluded from returned zips:

```gitignore
javac.*.args
```

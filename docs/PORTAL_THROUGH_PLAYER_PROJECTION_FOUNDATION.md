# Through-portal player projection foundation

This pass extends the first visual-only portal entity projection system so that player snapshots from the target shard can also be rendered through an active portal preview.

## What changed

- `PortalEntityProjectionManager` now queries `/players/near` alongside `/entities/near` while a player has an active portal preview context.
- Target-side player snapshots are projected through the same portal-local target/source basis used by mobs/entities.
- The viewing player is never projected back to themselves.
- Offline/stale authority snapshots are filtered out.
- Projected players are visual-only client-side proxy entities and are restricted to the viewing player.
- Projected players despawn when the preview context clears, expires, the target player leaves the projected area, or the target shard becomes unavailable.

## Config

```json
"portalThroughPlayerProjectionEnabled": true,
"portalThroughPlayerProjectionIncludeShadows": false,
"portalThroughPlayerProjectionShowDeadPlayers": false,
"portalThroughPlayerProjectionEntityType": "minecraft:player",
"portalThroughPlayerProjectionFallbackEntityType": "minecraft:zombie"
```

`portalThroughPlayerProjectionEntityType` is intentionally configurable because generic fake-player rendering depends on the local Minestom entity support surface. If `minecraft:player` is not available as a generic entity type in the local Minestom build, the manager falls back to `portalThroughPlayerProjectionFallbackEntityType`.

## Scope

This is visibility only.

It does not yet:

- apply skin/profile metadata,
- route attacks against projected players,
- route right-click player interactions,
- make players physically cross portals as entities,
- handle arrows/projectiles through portals.

Those should happen after projection position, lifetime, and visibility are confirmed stable.

# Through-portal player projection live proxy fix

## Problem

The first player projection pass queried the target shard's `/players/near` snapshots and then tried to render projected players using a generic `minecraft:player` entity type. In practice this could fail in two ways:

- The target Paper player snapshot can be absent or stale during fast handoff / gateway-only movement, even though the gateway knows the target player is currently on the other side of the portal.
- Generic `minecraft:player` entity spawning is not a reliable fake-player render path in this Minestom gateway. Real player rendering normally needs a dedicated fake-player/NPC packet/profile path.

Result: mobs could project through the portal, but other connected players were not visible.

## Fix

`PortalEntityProjectionManager` now supplements `/players/near` with live gateway player state:

- For each active portal preview, it scans connected gateway players.
- It selects players whose current `PlayerDimensionManager` dimension matches the portal target dimension.
- It filters by target-side distance around the previewed portal destination.
- It projects those live gateway player positions through the same target-to-source portal basis used for mob/entity projection.
- It still never projects the viewer back to themselves.

The visual proxy is now intentionally configured as `minecraft:zombie` by default. This is a visible placeholder proxy so we can validate position, lifetime, and projection behavior. A later fake-player/NPC pass can replace this with a proper skinned player model.

## New config

```json
"portalThroughPlayerProjectionUseGatewayLivePlayers": true,
"portalThroughPlayerProjectionEntityType": "minecraft:zombie",
"portalThroughPlayerProjectionFallbackEntityType": "minecraft:zombie"
```

## Scope

This is still visibility-only. Attack/right-click routing against projected players is not implemented here.

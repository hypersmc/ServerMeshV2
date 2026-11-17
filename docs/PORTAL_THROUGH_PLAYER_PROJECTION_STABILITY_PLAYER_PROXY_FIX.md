# Through-Portal Player Projection Stability / Player Proxy Fix

This pass tightens the first through-portal player visibility prototype after the zombie proxy test proved that the portal transform and live-player fallback were basically working.

## Fixes

- Keeps the portal entity projection context alive while the same active portal preview is still present.
  - Previously, the projection context could expire when the viewer stood still because the preview mapping timestamp was only refreshed by movement/look updates.
  - The projection tick now refreshes the existing interaction/projection context when it is still tied to the same active preview and same source dimension.
- Increases projection grace/TTL defaults so a standing-still viewer does not lose projected players just because no movement event rebuilt the preview.
- Changes the default projected player proxy type back to `minecraft:player` now that the live-player fallback exists.
- Changes the non-player fallback from `minecraft:zombie` to `minecraft:armor_stand` so unsupported player proxy rendering does not look like a real mob.

## Important limitation

The preferred proxy type is now `minecraft:player`, but Minestom/client support for spawning player models as generic entities may still require a dedicated fake-player/NPC packet path. If the player model does not render, the fallback is intentionally a neutral armor stand rather than a zombie.

## Config defaults changed

```json
"portalThroughEntityProjectionMissingGraceMillis": 2500,
"portalThroughEntityProjectionContextTtlMillis": 15000,
"portalThroughPlayerProjectionEntityType": "minecraft:player",
"portalThroughPlayerProjectionFallbackEntityType": "minecraft:armor_stand"
```

## Follow-up: fake-player profile bridge

`PORTAL_THROUGH_PLAYER_PROJECTION_FAKE_PLAYER_PACKET_FIX.md` replaces the invisible generic `minecraft:player` attempt with a per-viewer fake-player profile packet bridge. This is required because a vanilla client will not render a player-typed entity unless it has player info/profile data for that entity UUID.

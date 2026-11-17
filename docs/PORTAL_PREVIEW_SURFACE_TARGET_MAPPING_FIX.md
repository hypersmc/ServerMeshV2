# Portal Preview Surface + Target Mapping Fix

This update corrects the first portal preview pocket behavior after testing showed that the preview mostly looked like the current overworld behind the portal instead of target-dimension blocks.

## Fixes

- The preview now suppresses only the actual connected `minecraft:nether_portal` surface blocks for the viewer.
- Obsidian and real local blocks are not mutated.
- Suppressed portal blocks are replaced with target-dimension preview blocks instead of being kept as the vanilla purple surface.
- The preview volume now extends through the portal away from the player, not toward the player.
- The preview samples from a non-mutating Paper portal resolve result when available, so it can preview near the real target-side portal/landing instead of only using raw scaled coordinates.
- Preview portal resolving uses `allowCreate=false`, so simply looking at a portal should not create a target portal in Paper.
- Clearing/restoring still replays the captured original client-visible local block states.

## Protocol change

`PortalResolveRequest` now includes:

```java
boolean allowCreate
```

The existing constructor used by real transfers preserves the old behavior and sets `allowCreate=true`.
The preview manager uses the full constructor with `allowCreate=false`.

Paper's `PaperPortalService` now only auto-creates Nether portals when both are true:

- Paper config allows portal creation
- request `allowCreate` is true

## Config

`portalPreviewSuppressPortalSurface` now defaults to `true` in `configs/gateway.json`, matching the visual direction where the vanilla portal surface is removed for the preview viewer while the fake target pocket is active.

## Still visual-only

The preview remains client-side only. It does not mutate Paper, gateway world state, or authoritative block data.

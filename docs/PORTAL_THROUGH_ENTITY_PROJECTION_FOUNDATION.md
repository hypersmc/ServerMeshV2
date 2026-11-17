# Through-portal entity projection foundation

Adds the first visual-only pass for showing target-side entities through an active portal preview.

## What changed

- Added `PortalEntityProjectionManager` in the gateway.
- `PortalPreviewManager` now exposes a short-lived per-player `PortalEntityProjectionContext` built from the same source-preview -> target-real block mapping used for through-portal block interactions.
- While a portal preview is active, the projection manager:
  - polls the target shard around the previewed target portal area,
  - maps target-side entity positions back through the portal-local source/target basis,
  - spawns gateway-side proxy entities in the source client instance,
  - limits each proxy to the owning viewer using Minestom viewable rules,
  - removes proxies when the preview clears, the viewer leaves, or the target entity leaves the projected area.

## Scope

This is intentionally a visibility foundation only.

Supported now:

- target mobs/entities can appear visually through the portal preview,
- projected entities update position/yaw while the preview remains active,
- projected entities are per-viewer gateway proxies and do not mutate Paper or the source world.

Not included yet:

- attacking projected entities through the portal,
- right-clicking projected entities through the portal,
- projectile travel through portals,
- physical mob crossing through portals.

Those require a second mapping layer from fake projected entity id to real target Paper entity id.

## Config

New gateway config fields:

```json
"portalThroughEntityProjectionEnabled": true,
"portalThroughEntityProjectionIntervalMillis": 150,
"portalThroughEntityProjectionQueryRadiusBlocks": 24.0,
"portalThroughEntityProjectionAnchorMaxDistanceBlocks": 16.0,
"portalThroughEntityProjectionViewRadiusBlocks": 40.0,
"portalThroughEntityProjectionMissingGraceMillis": 450,
"portalThroughEntityProjectionMaxAnchors": 512,
"portalThroughEntityProjectionContextTtlMillis": 5000,
"portalThroughEntityProjectionDebug": false
```

## Notes

The projection deliberately reuses the existing portal preview block anchors instead of creating a separate portal geometry contract. That keeps this pass tied to what the viewer is already seeing and avoids showing entities when no valid preview mapping exists.

If projected mobs appear offset or too broad around side angles, tune this pass by tightening the anchor distance and adding stricter aperture visibility tests before implementing attack routing.

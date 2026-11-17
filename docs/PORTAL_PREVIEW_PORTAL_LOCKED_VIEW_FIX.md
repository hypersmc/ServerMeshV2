# Portal Preview Portal-Locked View Fix

This pass fixes a preview lifecycle problem where the fake target-world preview was still too dependent on the player's current crosshair/ray.

## Problem

The preview could disappear when the player looked down at the floor or moved their crosshair away from the portal opening, even while still standing in the portal's valid viewing/entry zone. That made the preview feel player-anchored instead of portal-anchored:

- looking through the portal rendered target blocks
- looking at the floor caused parts of the target preview to restore back to the current world
- the fake volume changed too much with player pitch/yaw

## Changes

Added a portal keep-alive zone. The preview remains active if either:

1. the player's look ray hits the connected nether portal opening, or
2. the player is close to the portal plane, within the connected portal's lateral/vertical zone, and their horizontal yaw still points generally through that portal side.

This means looking down at the floor no longer immediately clears the portal preview as long as the player is still in front of/inside the portal opening.

The preview key no longer includes a quantized view bucket. This reduces unnecessary restore/repaint churn caused by small pitch/yaw changes.

The old per-block eye aperture clipping is now configurable and disabled by default because it made the preview appear crosshair-anchored.

## New config

```json
"portalPreviewKeepAliveWhileNearPortal": true,
"portalPreviewKeepAliveDistanceBlocks": 3.0,
"portalPreviewKeepAliveLateralMarginBlocks": 0.75,
"portalPreviewKeepAliveVerticalMarginBlocks": 1.25,
"portalPreviewKeepAliveMinHorizontalDot": 0.10,
"portalPreviewClipBlocksToEyeAperture": false
```

## Notes

The preview is still client-side fake block state only. It does not mutate Paper or the gateway authoritative world. The obsidian frame remains real; only connected nether portal blocks are suppressed while the preview is active.

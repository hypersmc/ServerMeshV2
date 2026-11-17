# Portal Preview Side Mask Cutoff Fix

## Problem

The portal center/floor preview was stable, but from a shallow side angle about three blocks away the side cleanup masks still ran. That made source-side glowstone/bookshelves beside the physical frame disappear or look like they belonged to the target view even though the player was not meaningfully looking through the aperture.

This was different from the close-range side-strip problem: at this distance/angle the renderer should keep the normal framed preview and avoid aggressive side cleanup entirely.

## Fix

Added a side-mask cutoff gate used by the aggressive side cleanup paths:

- same-plane side source mask
- source-side visible-face clip mask
- side-owned band
- side-interior band
- frustum side candidate expansion/stencil

The gate requires:

1. The player is close enough to the portal plane.
2. The horizontal look direction is sufficiently portal-facing.
3. The actual look ray intersects the portal aperture with a small configurable margin.

If any of those fail, the side cleanup layers do not run. The ordinary center/floor/depth preview remains unchanged.

## New config

```json
"portalPreviewSideMaskCutoffEnabled": true,
"portalPreviewSideMaskMaxDistanceBlocks": 2.25,
"portalPreviewSideMaskMinLookDot": 0.32,
"portalPreviewSideMaskApertureMarginBlocks": 0.35
```

## Notes

This intentionally does not re-enable target-air ray marching, broad predictive overdraw, local edge overdraw, or source-side entry ghost slabs. The goal is to keep the good depth/floor behavior while preventing side cleanup from firing at shallow side angles where a normal player should mostly see the real source-world side of the frame.

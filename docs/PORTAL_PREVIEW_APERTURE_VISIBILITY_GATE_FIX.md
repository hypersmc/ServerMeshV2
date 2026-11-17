# Portal preview aperture visibility gate fix

This pass replaces the blunt side-mask cutoff with an aperture-visibility gate.

## Problem

The previous side cleanup cutoff used distance plus a portal-normal look-dot. That prevented the worst side-angle overreach, but it also disabled the side cleanup while the player was still legitimately looking through the portal opening from a shallow angle. The result was that source-world bookshelf/smooth-stone strips came back near the side of the aperture.

## Change

Side/source cleanup systems are still distance limited, but no longer require the camera to point mostly along the portal normal. Instead they require the camera to actually see the portal aperture:

- Fast path: the crosshair ray intersects the source portal plane inside the aperture.
- Peripheral path: sampled points across the aperture must be inside a configurable camera view cone.

This lets side cleanup stay active for valid shallow aperture views, while disabling it when the player is looking beside/around the obsidian frame.

## Config

New options:

```json
"portalPreviewSideMaskRequireApertureVisible": true,
"portalPreviewSideMaskViewConeDot": 0.58,
"portalPreviewSideMaskApertureSampleGrid": 3
```

Existing distance limiting is still used:

```json
"portalPreviewSideMaskCutoffEnabled": true,
"portalPreviewSideMaskMaxDistanceBlocks": 2.25,
"portalPreviewSideMaskApertureMarginBlocks": 0.35
```

`portalPreviewSideMaskMinLookDot` remains in config for compatibility with older files, but the new gate does not use it as the primary side cleanup decision.

## Preserved behavior

- Center/floor/depth rendering unchanged.
- No target-air raymarching.
- No pulling distant target blocks forward.
- No source-side entry ghost slabs.
- No broad predictive/local overdraw re-enabled.
- Gateway lighting unchanged.

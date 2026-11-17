# Portal Preview Side-Face Stencil and Light Compensation Fix

This pass continues the portal-frame/stencil model and does not re-enable source-side entry ghost slabs.

## Problem

Two visible issues remained:

1. Source-world side blocks, such as bookshelves beside the overworld test portal, could remain visible inside the portal view. The prior stencil treated most target-side blocks as full cubes and rejected side-wall blocks whose full body did not fit through the portal aperture.
2. When a source light block such as glowstone was hidden/replaced by the preview, the client could lose that local light contribution. Fake block changes do not provide a true vanilla-client light mask or shader layer.

## Changes

### Side-face stencil

`PortalPreviewManager` now treats side-wall blocks similarly to the earlier floor fix:

- floor blocks below the aperture use a top-face stencil test;
- ceiling blocks above the aperture use a bottom-face stencil test;
- side-wall blocks outside the aperture use their inner vertical face for the stencil test;
- ordinary middle/aperture blocks still use the stricter shrunken full-cube test.

This allows blocks visible through the portal's side edges to become target-world side-wall blocks instead of leaving source-world bookshelves/walls visible inside the rectangle.

New config:

```json
"portalPreviewSideVisibleOutsideApertureBlocks": 2,
"portalPreviewSideVisibleStartDepthBlocks": 1
```

The side range still obeys staged distance/range progress, so distant views should remain tighter while closer/in-portal views can show side context.

### Preview light compensation

Global gateway lighting was not changed. The gateway still uses `LightingChunk`.

Instead, preview rendering now has a conservative per-player fake-light compensation path:

- if a source light block is temporarily replaced by target air, it may be replaced with a fake invisible light carrier directly;
- if a source light block is hidden by a non-light target block, the renderer tries to place a nearby invisible fake light carrier in real source air;
- optional carriers can also be placed near target light blocks to encourage the client to keep the preview volume bright.

New config:

```json
"portalPreviewLightCompensationEnabled": true,
"portalPreviewLightCompensationBlock": "minecraft:light[level=15]",
"portalPreviewLightCompensationSearchRadiusBlocks": 2,
"portalPreviewLightCompensationReplaceAir": true,
"portalPreviewLightCompensationNearbyCarriers": true,
"portalPreviewLightCompensationForTargetLights": true
```

This is still a vanilla-client approximation. It does not create real volumetric fog or a true light-only layer, but it avoids changing global chunk lighting and should reduce sudden darkening when source light blocks are hidden by the portal preview.

## Notes

- Obsidian/source frame blocks remain real.
- `portalPreviewEntryGhostEnabled` remains false.
- Existing shard config is preserved.

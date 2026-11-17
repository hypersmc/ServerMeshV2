# Portal Preview Frame Flicker and Range Fix

This change addresses two issues seen while testing the staged portal preview:

1. The vanilla purple nether portal surface could visibly flash/reappear while the preview refreshed.
2. The preview could render deeper but still feel flat because side walls/floor did not appear until the very deepest layers.

## Flicker fix

`PortalPreviewManager` no longer restores every block from the old preview frame before sending the next frame. Restoring the old frame first re-sent the real `minecraft:nether_portal` aperture blocks, so the purple portal surface could briefly reappear before the next packet hid it again.

The manager now restores only stale positions that are not part of the next preview frame, then sends those restores and the next preview frame in one packet pass.

## Range/floor fix

The first layer behind the aperture remains tight, which keeps distant views from pasting side blocks around the obsidian frame. However, once the staged range is active, lateral/vertical expansion now reaches full size much earlier within the preview depth instead of ramping linearly across the entire depth.

This should allow floor and side context to appear while the preview renders further out.

## Default tuning

The preview now ramps from distant aperture-only viewing to full depth/range across a wider distance band:

- `portalPreviewFullDepthDistanceBlocks`: `2.25`
- `portalPreviewFullRangeDistanceBlocks`: `2.25`
- `portalPreviewRampStartDistanceBlocks`: `5.5`

This should keep far-distance portal views clipped/tight while allowing the full tunnel/range model once the player is close enough to the portal.

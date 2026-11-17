# Portal Preview Debug Ownership Overlay

This build adds a temporary diagnostic overlay for the Nether portal preview renderer.

## Goal

The remaining portal-preview issue is no longer a broad geometry failure: center depth and floor are mostly correct, but the left/right side strips still sometimes show source-world blocks. Repeated margin tuning is now mostly guessing, so this build makes the renderer visibly mark which preview layer owns each fake block.

## Config

New `configs/gateway.json` keys:

```json
"portalPreviewDebugOverlayEnabled": true,
"portalPreviewDebugOverlayTargetBlock": "minecraft:lime_stained_glass",
"portalPreviewDebugOverlayApertureBlock": "minecraft:yellow_stained_glass",
"portalPreviewDebugOverlayOwnedMaskBlock": "minecraft:magenta_stained_glass",
"portalPreviewDebugOverlayMaskOnlyBlock": "minecraft:red_stained_glass"
```

The overlay is enabled by default in this diagnostic zip. Disable `portalPreviewDebugOverlayEnabled` to return to normal target-world rendering.

## Meaning of colors

- `lime_stained_glass`: normal target-rendered preview coordinate.
- `yellow_stained_glass`: vanilla portal aperture mask coordinate.
- `magenta_stained_glass`: portal-owned mask coordinate that is allowed to direct-fill from the mapped target coordinate.
- `red_stained_glass`: pure source-hide mask coordinate.
- unchanged source blocks, such as visible bookshelves/smooth stone, mean the renderer did not claim that coordinate at all, or a later real chunk/block resend restored it.

## Important behavior

When this overlay is enabled, preview-local supplemental light carriers are skipped so they do not hide the ownership colors. The normal light-compensation behavior is unchanged when the overlay is disabled.

This build intentionally does not change the portal geometry rules. It is meant to make the next video diagnostic instead of another blind edge-margin patch.

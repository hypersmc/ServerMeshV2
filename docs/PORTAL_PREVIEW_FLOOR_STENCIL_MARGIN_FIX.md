# Portal preview floor stencil margin fix

This pass keeps the newer portal-frame/stencil model, but relaxes only the vertical aperture fit so floor and ceiling blocks in the target world can be visible through the frame.

## Problem

The previous frame-geometry/stencil pass required a shrunken body of every fake preview cube to project fully inside the source portal aperture. That helped reduce side leakage around the obsidian frame, but it also rejected blocks just below the target portal opening.

Minecraft portal floors are usually one block below the portal aperture. When those floor blocks are projected through the portal plane, their lower cube corners can land slightly below the bottom aperture edge even though the visible surface should be seen through the portal window.

Result: the preview looked much better overall, but the destination floor was missing.

## Change

Added `portalPreviewApertureVerticalMarginBlocks`.

The stencil now uses:

- tight lateral margin from `portalPreviewRayMarginBlocks`, preserving left/right frame clipping;
- softer vertical margin from `portalPreviewApertureVerticalMarginBlocks`, allowing destination floor/ceiling blocks to appear through the portal.

This avoids returning to source-side entry ghost slabs and keeps the preview model closer to an Immersive-Portals-style framed view.

## Default

```json
"portalPreviewApertureVerticalMarginBlocks": 1.15
```

Increase slightly if the destination floor is still clipped. Decrease if too much target-world content appears above/below the portal frame.

# Portal Preview Edge Face Sample Fix

This pass keeps the depth-preserving portal preview model and fixes the remaining side/floor edge leaks without returning to source-side ghost slabs.

## Problem

After the depth-preserve mask fix, the central portal view stayed stable and target blocks no longer collapsed forward. However, blocks along the left/right/bottom aperture edges could still show source-world blocks such as bookshelves or smooth stone.

The old side/floor stencil mostly tested only centers/corners. Thin visible slices of a block face at the inside portal edge could be rejected even though the face was visible through the portal opening.

## Change

`PortalPreviewManager` now uses a configurable sample grid over visible floor/ceiling/side faces:

- side-wall faces use grid sampling instead of center/corner-only checks;
- floor/ceiling faces use grid sampling instead of requiring every face corner to fit;
- target blocks are still sampled at their direct mapped target coordinate;
- no target-air ray marching is reintroduced;
- no source-side entry ghosting is reintroduced;
- predictive/local broad overdraw remains disabled by default.

New config:

```json
"portalPreviewEdgeFaceSampleGrid": 5
```

This is intentionally portal-local/face-based. It should allow more correct target-world side and floor blocks to render inside the aperture while avoiding the earlier regression where target blocks painted beside the physical frame.

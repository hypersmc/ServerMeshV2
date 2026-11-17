# Portal Preview Side Frustum Stencil Fix

This pass targets the remaining left/right bookshelf and smooth-stone strips that appeared when the player moved closer to the portal.

The floor/depth model was kept intact because it was behaving much better after the depth-preserving mask fixes. The issue was specific to the vertical side edges: the candidate volume and face-grid stencil still behaved too much like a rectangular portal slice, so close-range side blocks were rejected and the real source-side blocks stayed visible.

## Changes

- Added a portal-local side-frustum stencil for left/right side blocks.
- The side test now estimates the eye-through-aperture frustum at the candidate block depth.
- A side block is accepted when its AABB overlaps that frustum in portal-local lateral and vertical space.
- This is not broad view-relative overdraw: the block still has to be behind the portal plane and inside the eye-to-aperture frustum.
- The existing floor/depth behavior remains unchanged.
- Target-air ray marching remains disabled, so deeper walls are not pulled forward.
- Entry ghost slabs remain disabled.

## New config

```json
"portalPreviewSideFrustumStencilEnabled": true,
"portalPreviewSideFrustumLateralMarginBlocks": 0.2,
"portalPreviewSideFrustumVerticalMarginBlocks": 0.35
```

The frustum side candidate expansion is also part of this pass so the renderer considers enough side blocks before applying the stencil:

```json
"portalPreviewFrustumSideCandidateExpansionEnabled": true,
"portalPreviewFrustumSideCandidateMaxBlocks": 6,
"portalPreviewFrustumSideCandidateMarginBlocks": 0.25
```

## Expected result

When the player moves closer to the portal, the visible left/right target-side volume should widen naturally through the aperture instead of exposing source-side bookshelves or smooth stone at the inner frame edge.

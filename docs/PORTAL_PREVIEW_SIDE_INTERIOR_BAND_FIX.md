# Portal Preview Side Interior Band Fix

This pass keeps the depth-preserving framed/stencil model and targets the remaining left/right side leaks visible after the floor face sampling fix.

## Problem

The destination floor was rendering correctly, but the left and right inner portal edges still showed source-world blocks such as bookshelves, glowstone, dark stone, or smooth stone. The strict target stencil was still too conservative for vertical side faces: a thin slice of the side wall was visible through the aperture, but the candidate block/face failed the normal fit check and the source block remained visible.

## Fix

Added a narrow portal-local side interior ownership band:

- only applies to block columns immediately outside the aperture lateral range;
- only applies near the portal aperture vertical range;
- uses the visible inner side face, not the block center;
- samples the face grid through the portal aperture with a side-only aperture margin;
- remains depth-preserving: it samples the direct mapped target coordinate and never ray-marches deeper or pulls far blocks forward;
- does not re-enable source-side entry ghost slabs;
- does not re-enable predictive/local broad overdraw.

When the side band owns a coordinate, the normal mask pipeline can either render the direct mapped target block or hide the source block if the mapped target coordinate is air/missing.

## New config

```json
"portalPreviewSideInteriorBandEnabled": true,
"portalPreviewSideInteriorBandLateralBlocks": 2,
"portalPreviewSideInteriorBandApertureMarginBlocks": 0.85,
"portalPreviewSideInteriorBandVerticalMarginBlocks": 0.35
```

## Intention

The floor fix should stay unchanged. This fix is only for the remaining left/right vertical edge strips inside the portal view.

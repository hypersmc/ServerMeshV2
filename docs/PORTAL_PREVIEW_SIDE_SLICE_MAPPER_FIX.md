# Portal Preview Side Slice Mapper Fix

This pass targets the remaining left/right bookshelf/smooth-stone strips that stayed visible when standing close to the portal.

The previous side fixes either:

- were too broad and painted target blocks beside the frame, or
- were too conservative and did not claim the near side slices at all.

## Change

A new portal-local side-slice mapper was added to `PortalPreviewManager`.

For the first few left/right columns behind the portal plane, it:

1. samples the inner visible side face of the candidate block,
2. projects those samples from the player eye through the source portal plane,
3. only accepts the block if that face actually projects through the portal aperture,
4. direct-samples the corresponding target coordinate at the same depth,
5. masks the source block if the direct target coordinate is air/missing.

It does **not**:

- ray-march deeper into the target world,
- pull far target blocks forward,
- re-enable source-side entry ghost slabs,
- use broad predictive overdraw,
- change global chunk lighting.

## Config

New gateway config values:

```json
"portalPreviewSideSliceMapperEnabled": true,
"portalPreviewSideSliceLateralBlocks": 3,
"portalPreviewSideSliceDepthBlocks": 8,
"portalPreviewSideSliceVerticalMarginBlocks": 0.75,
"portalPreviewSideSliceApertureMarginBlocks": 0.3
```

The side-slice mapper is still gated by the existing portal aperture visibility gate, so it should stay inactive when looking beside/around the frame rather than through the opening.

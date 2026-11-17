# Portal Preview Side Owned Band Fix

This pass keeps the depth-preserving framed portal preview model and adds one
narrow portal-local fallback for the remaining left/right side leaks.

## Problem

After the depth-preserve and floor fixes, the center and floor of the portal view
were much better, but moving closer to the portal could still expose source-world
bookshelves/smooth stone on the inner left/right aperture edges.

The stricter ray/face stencil avoided broad target-block bleeding, but it was too
conservative for very close side strips. Those strips are visible because vanilla
clients do not have a real portal stencil: if ServerMesh does not fake a block at
that source coordinate, the client simply keeps rendering the source block.

## Fix

A new depth-preserving side ownership band is added:

- `portalPreviewSideOwnedBandEnabled`
- `portalPreviewSideOwnedBandLateralBlocks`
- `portalPreviewSideOwnedBandDepthBlocks`
- `portalPreviewSideOwnedBandVerticalMarginBlocks`
- `portalPreviewSideOwnedBandMinRangeProgress`

When the player is close enough to the portal, the first few left/right columns
behind the portal plane are owned by the portal view. Each owned coordinate uses
only the direct mapped target coordinate at the same preview depth.

If that direct target block is solid, it is rendered. If it is air or missing,
the source block is masked using the existing target-air mask path.

## Important constraints preserved

- No target-air ray marching.
- No pulling distant target blocks forward.
- No source-side entry ghost slabs.
- No broad predictive or local overdraw.
- Existing floor/depth behavior is unchanged.
- Same-plane side masking remains mask-only.

This is intended to remove close-range bookshelf/smooth-stone edge leaks without
reintroducing the earlier outside-frame target block bleed.

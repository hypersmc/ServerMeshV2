# Portal preview same-plane side mask fix

This pass targets the remaining left/right source-world strips visible inside the portal view after the floor/depth fixes.

## Problem

The framed/stencil model now preserves depth correctly, but side blocks on the source portal plane can still appear as thin vertical bookshelf/glowstone strips at the inside aperture edge. Those blocks are not target-depth preview blocks; they are source-world blocks immediately beside the portal aperture whose inner face remains visible because a vanilla client has no true portal stencil.

Earlier broad edge masks could hide those strips, but they also allowed target blocks to appear beside the physical frame. That was wrong.

## Change

Added a narrow same-plane side source mask:

- `portalPreviewSamePlaneSideMaskEnabled`
- `portalPreviewSamePlaneSideMaskLateralBlocks`
- `portalPreviewSamePlaneSideMaskVerticalMarginBlocks`
- `portalPreviewSamePlaneSideMaskPreserveFrameBlocks`

This pass only hides source blocks on the same portal plane immediately beside the aperture. It is mask-only:

- it does not paint target blocks on the source plane;
- it preserves obsidian and crying obsidian frame blocks;
- it does not use ray-marching;
- it does not pull deeper target blocks forward;
- it does not re-enable source-side entry ghost slabs.

Deeper target blocks are still rendered by the existing depth-preserving target-side volume.

## Expected result

The left/right bookshelf or glowstone strips visible inside the portal boundary should be reduced or hidden, while real source blocks beside the frame should not be replaced by target-world blocks.

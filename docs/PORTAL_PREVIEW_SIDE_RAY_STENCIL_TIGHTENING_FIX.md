# Portal preview side ray-stencil tightening fix

This pass tightens the left/right side-frustum preview logic.

## Problem

The previous side-frustum stencil allowed side target blocks using a depth-slice AABB/frustum range overlap. That made the side context appear when moving closer, but it was too permissive: blocks could pop in around the portal frame because the test did not prove that the eye-to-block ray actually passed through the source portal aperture.

## Change

`PortalPreviewManager` now keeps the side candidate expansion, but the side-frustum acceptance test is ray/stencil based:

- candidate side blocks are still generated so close-to-portal views can see enough left/right context;
- a side block is accepted only when sampled points on its real cube surface project through the source portal aperture;
- the projection is tested against the portal rectangle before the target block is sent;
- this preserves the depth-correct model and avoids broad view-based overdraw.

This is intended to reduce the weird view-reactive side popping while still allowing side blocks that are genuinely visible through the portal opening.

## Preserved behavior

- No target-air raymarching.
- No pulling far target blocks forward.
- No source-side entry ghost slabs.
- No global lighting or chunk-type changes.
- Existing floor/depth behavior is left unchanged.

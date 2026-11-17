# Portal preview owned-mask depth-preserve fix

This pass fixes the regression introduced by the previous owned-mask air fill logic.

## Problem

The portal-owned edge mask correctly tried to prevent source-world blocks such as bookshelves/glowstone/walls from leaking inside the portal aperture. However, when the direct mapped target coordinate was air, the gateway ray-marched deeper into the target scene, found the first non-air target block, and rendered that deeper block at the nearer local preview coordinate.

That hid source leaks, but it collapsed target depth. Walls/floors that should have remained several blocks behind the target portal appeared to move up to the portal/viewer.

## Fix

- Target-air ray-march fill is disabled by default.
- Portal-owned mask positions now sample only their direct mapped target coordinate.
- If the direct target sample is air or missing, the configured mask block is used instead.
- Deeper target blocks are still rendered by the normal preview depth layers at their real mapped depth.
- Snapshot fetching no longer expands around mask positions for depth-collapsing target-air fill.

## Kept behavior

- Source blocks inside the portal-owned aperture edge can still be hidden.
- Source-side ghost slabs remain disabled.
- Predictive/local overdraw remain disabled by default.
- Global chunk lighting is untouched.

## Config

`portalPreviewTargetAirRaycastDepthBlocks` now defaults to `0`.

The field remains present for config compatibility, but the current renderer intentionally does not use ray-marched target-air solid fill because it breaks depth correctness.

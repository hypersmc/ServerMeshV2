# Portal preview interior edge mask fix

This pass keeps the safer framed/stencil model from the edge-overdraw rollback, but adds a narrow **mask-only** pass for source-world leaks that are visible inside the portal aperture boundary.

## Problem

After rolling back the aggressive local edge overdraw, target-world blocks stopped painting beside the frame, but source-world blocks could still leak inside the portal opening at the left/right/bottom interior edges. Examples include overworld bookshelves, glowstone, dark wall strips, or floor edge strips remaining visible in the portal view even though the target world should own that screen area.

## Approach

The renderer now separates three decisions:

1. **Target render layer**: target-world blocks are still only painted when they pass the strict portal aperture/stencil test.
2. **Interior source mask layer**: if the strict stencil rejects a block but some part of the block projects through the actual aperture interior, the source block is hidden as mask-only.
3. **Outside-frame world**: blocks beside the physical obsidian frame remain source-world blocks.

The new interior edge mask is intentionally not a target renderer. It sends air/light-carrier masks for source leaks, but does not use the guard band as permission to paint target-world blocks outside the aperture.

## New config

```json
"portalPreviewInteriorEdgeMaskEnabled": true,
"portalPreviewInteriorEdgeMaskMaxDepthBlocks": 0,
"portalPreviewInteriorEdgeMaskLateralMarginBlocks": 0.08,
"portalPreviewInteriorEdgeMaskVerticalMarginBlocks": 1.25
```

`portalPreviewInteriorEdgeMaskMaxDepthBlocks: 0` means the mask may apply at any active preview depth. The lateral margin is intentionally tiny to avoid target/source changes beside the frame. The vertical margin is larger so floor/ceiling interior edge leaks can still be hidden.

## Preserved behavior

- `portalPreviewEntryGhostEnabled` remains false.
- `portalPreviewPredictiveOverdrawEnabled` remains false by default.
- `portalPreviewLocalEdgeMaskEnabled` remains false by default.
- Gateway chunk lighting remains unchanged.
- Target-world blocks should not be painted outside the portal frame.

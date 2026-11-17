# Portal preview local edge overdraw fix

This pass keeps the stable portal-frame/stencil preview model and avoids re-enabling source-side entry ghost slabs.

## Problem

The portal preview was mostly stable, but source-world edge blocks could still remain visible inside the portal view. In the current test room this showed up as overworld-only bookshelves/glowstone/walls at the portal side edge even when that screen area should have belonged to the target world.

The older target-side preview volume only emitted fake blocks behind the portal plane. Same-plane source blocks beside the aperture were not part of that target volume, so they could remain visible even when the portal projection should have hidden them. If the mapped target side had air there, the correct visual is still to hide the source block, not to leave the overworld block visible.

## Changes

- Added a portal-owned local edge mask around the source aperture plane.
- Same-plane edge blocks near the aperture can now be owned by the portal view.
- Portal-owned edge blocks map to the target portal frame and sample the first target-side depth layer.
- If the mapped target block is air or missing, the source block is intentionally masked with air/light-carrier rather than left visible.
- Obsidian and crying obsidian frame blocks are preserved by default.
- Predictive overdraw margins were made slightly more aggressive for side-edge cases.

## New config

```json
"portalPreviewLocalEdgeMaskEnabled": true,
"portalPreviewLocalEdgeMaskLateralBlocks": 2,
"portalPreviewLocalEdgeMaskVerticalBlocks": 1,
"portalPreviewLocalEdgeMaskDepthBlocks": 1,
"portalPreviewLocalEdgeMaskApertureMarginBlocks": 1.75,
"portalPreviewLocalEdgeMaskPreserveFrameBlocks": true
```

Also tuned:

```json
"portalPreviewPredictiveOverdrawLateralMarginBlocks": 1.25,
"portalPreviewPredictiveOverdrawVerticalMarginBlocks": 1.5,
"portalPreviewSideFaceApertureMarginBlocks": 1.15
```

## Notes

This is still a vanilla-client approximation. There is no true client-side stencil buffer, so this pass deliberately overdraws a small guard band near the portal rectangle. The goal is to make portal-owned pixels show target blocks or nothing, instead of leaking source-world blocks.

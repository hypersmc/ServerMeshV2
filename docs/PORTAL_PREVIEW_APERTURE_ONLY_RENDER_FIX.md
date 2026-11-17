# Portal Preview Aperture-Only Render Fix

This follow-up fixes the render regression where the target preview looked like a large block pocket pasted around/behind the portal frame.

## Problem

The previous pass re-enabled per-block eye/aperture clipping and delayed expansion, but the renderer still built a widened 3D target volume behind the source portal. With ordinary vanilla fake block changes, that is not a real render mask; from normal angles it can still look like copied terrain occupying the portal area instead of a controlled portal aperture.

## Change

- The stable preview renderer is aperture-only again.
- Fake target blocks are only placed on columns that correspond to actual connected `minecraft:nether_portal` blocks.
- No lateral or vertical context is drawn outside the portal aperture.
- `portalPreviewLateralRadiusBlocks` and `portalPreviewHeightBlocks` are set to `0` in the default config.
- `portalPreviewClipBlocksToEyeAperture` is disabled by default because the aperture-only renderer no longer needs the experimental expanded-volume clip.

## Result

The obsidian frame and surrounding source-world blocks stay real. The preview can still stage depth as the player approaches/enters the portal, but it cannot paste target-world terrain around the sides, floor, or back of the portal frame.

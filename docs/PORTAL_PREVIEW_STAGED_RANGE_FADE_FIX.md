# Portal Preview Staged Range + Fade Fix

This pass corrects the previous target-range volume behavior without collapsing the preview back to aperture-only rendering.

## Problem

The target-side range volume was useful when the player was close to or inside the portal, but from a distance it drew fake target-side blocks beside the obsidian frame. That made the destination side/context look pasted around the source portal instead of visible through it.

The near/in-portal view also did not render far enough, so normal source-world terrain could still be visible at the end of the fake preview volume.

## Changes

- Preview side/context range is now staged by distance to the portal plane.
  - Far away: tight, aperture-clipped view with no lateral/vertical expansion.
  - Moving into the portal: lateral/vertical range ramps up.
  - Close/inside: full configured target-side range volume is rendered.
- Distant/staged previews are clipped through the actual portal aperture even when the global experimental clip flag is disabled.
- Full preview depth was increased from 6 to 14 blocks.
- Added an optional fake fade/occlusion cap at the deepest layers.
  - This only applies when the preview has reached full configured depth.
  - It only replaces target air, preserving real target-side solid blocks.
  - The default cap block is `minecraft:black_concrete` because vanilla fake block changes cannot do a real shader fade/mask.

## New config values

```json
"portalPreviewDistanceApertureClipEnabled": true,
"portalPreviewFullRangeDistanceBlocks": 0.65,
"portalPreviewFadeAtMaxDepthEnabled": true,
"portalPreviewFadeDepthBlocks": 2,
"portalPreviewFadeBlock": "minecraft:black_concrete"
```

## Notes

This is still a no-client-mod illusion. The fade is an opaque cap, not a true transparent portal shader. It is meant to prevent source-world bleed-through at the end of the preview tunnel while keeping Paper authoritative for the real portal transfer.

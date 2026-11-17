# Portal preview aperture mask and floor depth fix

This update keeps the stable frame/stencil portal preview model and avoids re-enabling the experimental source-side entry ghost slab.

## Problems addressed

1. The vanilla nether portal surface/particles could reappear while the preview was active, especially if a normal chunk/live update resent the real `minecraft:nether_portal` blocks between full preview refreshes.
2. The destination-side floor was visible after the previous face-stencil fix, but it was still too shallow because floor layers below the aperture followed the same vertical expansion ramp as side/ceiling context.

## Changes

- Added `portalPreviewApertureReplacementBlock`, defaulting to `minecraft:structure_void`.
  - The aperture is still client-side fake only.
  - `structure_void` is used as an invisible non-portal block so the client does not briefly render nether portal particles/overlay if the source chunk refreshes while preview is active.
  - This can be changed back to `minecraft:air` if a client/version renders structure void unexpectedly.
- While a preview is active but the full preview frame is throttled, the gateway now still re-sends the small aperture mask.
  - This keeps the portal aperture suppressed without forcing a full target snapshot/refetch every movement tick.
- Added explicit floor projection controls:
  - `portalPreviewFloorVisibleBelowApertureBlocks`
  - `portalPreviewFloorVisibleStartDepthBlocks`
- The target-side preview now allows configured floor layers below the aperture from early depth layers while still using the eye/aperture stencil.

## Intent

The preview should remain a framed view through the portal, not a source-side ghost volume. The obsidian frame and surrounding source-world blocks remain real. The target-side floor can now extend farther into the visible scene through the frame, and the purple portal aperture should be suppressed more consistently.

# Portal preview entry ghost stability fix

This pass keeps the portal preview side locked while the player is inside or directly against the portal plane and makes the source-side entry ghost start earlier.

## Problem

The previous entry ghost pass still behaved like a pasted target rectangle in some movement paths:

- the active preview could blink when the player looked down or turned while stepping into the portal;
- the preview normal could flip as soon as the player crossed the mathematical portal plane, causing the target face/entry volume to jump to the opposite side;
- the short entry ghost depth did not cover enough of the approach floor/sides before the player reached the aperture.

## Changes

- `PortalPreviewManager` now keeps an already-active preview alive while the player remains in the near-portal geometry, even when the look ray is no longer directly through the aperture.
- The preview normal is locked to the side that opened the current preview while the player is inside/near the portal plane. It can still flip once the player clearly leaves that close region and views the portal from the other side.
- `ActivePreview` records the source portal key and locked source normal.
- The source-side entry ghost now starts earlier and reaches farther toward the player:
  - `portalPreviewEntryGhostDepthBlocks: 6`
  - `portalPreviewEntryGhostFullDistanceBlocks: 1.25`
  - `portalPreviewEntryGhostRampStartDistanceBlocks: 4.75`
- The keep-alive volume was widened slightly so looking at the entry floor/sides while walking in does not restore source-world blocks mid-transition.

## Notes

The preview is still only client-side fake block changes. It does not mutate Paper or gateway authoritative world state.

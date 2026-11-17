# Portal preview view-gated aperture fix

This pass adjusts the first portal preview pocket after video testing showed that the
preview activated too broadly while the player walked around the portal.

## Problem

The previous preview pass searched for the nearest portal block and rendered the fake
pocket whenever the player was nearby. That caused the preview to paint target blocks
onto the side/back of the portal frame and made the portal feel like a moving fake wall
instead of a view through the portal.

The aperture plane also sampled target blocks directly. If the target-side portal was
oriented differently, this could repaint purple portal blocks back into the local
opening.

## Changes

- Preview rendering is now gated by the player's look direction.
  - The player must be looking through the portal plane, not just standing near it.
  - Side/back/off-angle views clear the preview and restore captured real blocks.
- The aperture plane is now sent as client-side air when portal surface suppression is
  enabled.
  - Target-dimension blocks are drawn behind that cleared plane.
  - This avoids repainting the target portal surface into the local portal opening.
- Target `minecraft:nether_portal` blocks sampled from target snapshots are treated as
  air for preview purposes.

## Notes

This remains visual-only per-player fake block state. Paper and the gateway authoritative
world are not mutated. Real transfer still uses the Paper-backed portal resolve/transfer
path.

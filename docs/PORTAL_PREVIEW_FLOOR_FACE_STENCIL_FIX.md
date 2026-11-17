# Portal preview floor face stencil fix

Follow-up to the frame/stencil preview work.

The preview was finally behaving like a framed window instead of repainting the
source-side approach, but target-side floor blocks were still clipped too
aggressively. The full-block stencil test required every shrunken cube corner to
project through the portal aperture. That is correct for walls and side blocks,
but it rejects most floor blocks because their lower cube corners are naturally
below the vanilla portal rectangle.

This pass keeps the strict full-cube stencil for blocks inside the portal height,
but changes floor/ceiling candidates to use face tests:

- blocks below the aperture must project their top face through the portal frame;
- blocks above the aperture must project their bottom face through the portal frame;
- lateral clipping remains strict, so this does not reintroduce source-side slabs
  or side leakage around the obsidian frame.

No source-side entry ghosting was re-enabled. The preview remains a portal-frame
view, not a player-relative ghost volume.

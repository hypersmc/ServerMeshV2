# Portal preview aperture mask, side-face stencil, and light compensation pass

This pass continues the stable portal-frame/stencil model. It does **not** re-enable
source-side entry ghost slabs.

## What changed

- Aperture mask blocks are sent at the end of each preview packet batch so the
  mask wins over stale or real `minecraft:nether_portal` block resends in the
  same refresh.
- The default aperture replacement was changed from `minecraft:structure_void` to
  `minecraft:light[level=15]`.
  - This remains a non-portal invisible block for normal clients.
  - It also provides local light in the aperture while the real portal surface is
    hidden.
- Side-wall stencil checks no longer require the preview block center or every
  side-face corner to project through the portal aperture.
  - Floor and side blocks visible through a framed portal often have centers
    outside the raw portal rectangle.
  - Side faces now use a partial face-overlap stencil with a bounded side-only
    aperture margin.
- The explicit target-side side range default was widened from 2 to 4 blocks.
  - This is still clipped through the portal frame; it does not repaint the
    source-side approach floor or player-side slabs.

## New / changed config

```json
"portalPreviewApertureReplacementBlock": "minecraft:light[level=15]",
"portalPreviewSideVisibleOutsideApertureBlocks": 4,
"portalPreviewSideFaceApertureMarginBlocks": 0.85
```

## Reasoning

The previous frame/stencil model was stable, but source-only edge blocks such as
bookshelves/glowstone could still remain visible inside the portal view. The
cause was too-strict center/full-face clipping: side blocks at the frame edge are
only partially visible through the aperture, so their centers/corners often live
outside the strict portal rectangle even though a visible face slice should be
replaced by target-world blocks.

The light block aperture mask is also a preview-local lighting aid. It avoids the
bad global chunk-lighting change while helping compensate when the preview hides
source light blocks near the portal.

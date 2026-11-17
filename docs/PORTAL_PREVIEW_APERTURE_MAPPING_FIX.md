# Portal Preview Aperture Mapping Fix

This pass refines the first portal preview pocket so the visual illusion better matches the intended design.

## Problems fixed

- The preview only replaced the vanilla portal interior, leaving the obsidian frame as a hard visual wall when the player tried to look through the portal.
- `portalPreviewLateralRadiusBlocks` was effectively not used by the rendered aperture, so the view was only the small vanilla portal face rather than a wider through-portal pocket.
- Preview target sampling used Paper's safe landing result as the visual camera anchor. That is correct for actual transfer, but wrong for preview because safe landing positions are beside/in front of portals and can make the preview look locked to the target portal placement.
- Sampling at target depth zero could repaint the target portal surface into the preview, reintroducing the purple plane the preview was supposed to suppress.

## New behavior

- Preview now anchors to the coordinate-mapped source portal center, not the player's current standing position and not Paper's safe landing output.
- Paper `/portal/resolve` is still called with `allowCreate=false` to validate/load the target side, but the preview camera remains anchored to the mapped portal center.
- The local aperture plane uses:
  - the collected portal width,
  - `portalPreviewLateralRadiusBlocks`, and
  - `portalPreviewHeightBlocks`.
- When `portalPreviewSuppressPortalSurface=true`, the fake aperture can visually cut through the obsidian frame for that one player, making the portal behave more like a window.
- Target blocks are sampled one block past the mapped target portal plane to avoid drawing the target portal surface back into the view.

## Safety

The preview remains client-side only. It sends per-player fake block changes and never mutates the gateway world or Paper world.


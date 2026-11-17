# Portal Preview Surface Restore Fix

This follow-up fixes the first portal preview pocket foundation behavior where the
preview renderer aggressively suppressed the vanilla Nether portal surface. From
some viewpoints or after stepping slightly away from the portal, the client could
be left looking at an obvious hole/air pocket with only portal particles visible.

## Changes

- Added gateway config:
  - `portalPreviewSuppressPortalSurface` default `false`
- The preview now keeps vanilla portal blocks visible by default and renders the
  fake target-dimension pocket behind the translucent portal surface.
- Portal surface suppression remains available as an opt-in experiment, but it is
  no longer the default first-pass behavior.
- `PortalPreviewManager` now records the original client-visible block state for
  every fake preview block when rendering a preview.
- Preview clearing restores those captured original states first, falling back to
  the current gateway instance block only if needed.

## Reasoning

A vanilla client does not support a render-mask portal. The safest first visual
illusion is therefore:

1. leave the real portal surface visible,
2. render a small target-dimension fake pocket behind it,
3. restore all fake changes deterministically when the preview changes, clears,
   or the player transfers.

This avoids client-only holes in the portal face while preserving the visual
preview effect through the purple transparent surface.

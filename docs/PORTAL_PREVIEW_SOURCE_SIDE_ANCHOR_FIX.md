# Portal Preview Source-Side Anchor Fix

This pass fixes the preview still behaving as if the Paper resolver/landing side owned the portal front/back decision.

## Problem

The preview could show the same destination side from both sides of the source portal. Paper may choose one safe landing side for a real transfer, but the visual preview must be driven by the side of the source portal the player is viewing through.

That meant front/back test blocks around the destination portal could appear wrong, because the gateway used the Paper-reported landing side instead of preserving the source portal face.

## Change

- Preview resolve now sends the actual source portal axis instead of deriving it indirectly.
- The gateway maps the source portal face normal to the target portal face when the destination portal has the same axis.
- Paper non-mutating preview resolves now report the requested compatible face normal instead of the selected safe landing side.
- Real transfers still use the safe landing side selected by Paper.

## Result

For matching-axis portals:

- Viewing the +Z face of an X-axis source portal samples the +Z side of the destination portal.
- Viewing the -Z face samples the -Z side.
- Viewing the +X/-X faces of Z-axis portals behaves the same way.

This makes the preview side a property of the portal face, not the player's exact position or Paper's chosen transfer landing side.

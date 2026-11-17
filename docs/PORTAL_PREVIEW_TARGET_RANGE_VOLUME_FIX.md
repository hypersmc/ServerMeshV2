# Portal Preview Target Range Volume Fix

This pass reverts the aperture-only preview model because it removed the side/context rendering that the portal preview needs.

## Behavior

- The preview again renders a configurable volume around the destination portal face.
- `portalPreviewLateralRadiusBlocks` controls how many blocks left/right of the destination portal can be sampled.
- `portalPreviewHeightBlocks` controls how many blocks above/below the destination portal can be sampled.
- The volume is still anchored to the source portal plane and source-side preview normal.
- The obsidian frame is not mutated; only per-player fake block changes are sent.
- `portalPreviewClipBlocksToEyeAperture` remains available as an optional safety switch, but defaults to `false` for the target-range volume model.

## Reason

The previous aperture-only pass prevented obvious side leakage, but it also collapsed the preview into a front-only strip. The intended visual model is closer to: render the target world blocks within a configured range around the portal on the other side, so side walls/bookshelves/context are visible through the portal.

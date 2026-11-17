# Portal Preview Render Leak Fix

This pass fixes the target-preview blocks leaking around the side/back of the obsidian frame.

## Problem

The portal-locked preview kept the fake target volume stable while standing near or inside the portal, but the old eye/aperture block clip was disabled. With lateral/vertical context enabled, fake target blocks could be visible beside the frame instead of only through the portal opening.

## Changes

- Re-enabled `portalPreviewClipBlocksToEyeAperture` by default and in `configs/gateway.json`.
- Kept the clip eye-position based instead of yaw/pitch/crosshair based, so looking down while standing in the portal does not clear or reshape the preview.
- Added an eye-position bucket to the preview key when clipping is enabled. This forces stale fake blocks to be restored/repainted when the player steps around the portal frame.
- Delayed lateral/vertical expansion so the first layer behind the portal aperture stays tight. Deeper layers can still widen to show target-world context.

## Result

The obsidian frame remains real, only the vanilla portal aperture is suppressed, and target-world context should no longer appear pasted around the portal sides.

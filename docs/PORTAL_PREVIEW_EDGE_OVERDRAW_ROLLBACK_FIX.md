# Portal Preview Edge Overdraw Rollback Fix

This change backs off the aggressive edge-overdraw/local-edge mask defaults that made the
portal preview feel view-relative again.

## Problem

The previous pass split target rendering from source masking, but the mask layer was still
too wide. Around shallow side angles it could hide/source-replace blocks beside the physical
portal frame, which made blocks appear to change based on the camera view instead of being
strictly owned by the portal rectangle.

## Change

- Disabled predictive overdraw by default.
- Disabled the local edge mask by default.
- Reduced side-wall target expansion from 4 blocks to 2 blocks.
- Tightened side-face aperture tolerance from 0.45 to 0.20 blocks.
- Left the implementation available behind config flags for future tuning, but made the
  default runtime path prefer the stable aperture/stencil model.

## Current model

Target-world blocks should only render when they pass the portal aperture/stencil tests.
Source-world blocks beside the obsidian frame should stay source-world, even when the
player looks at a shallow angle along the side of the frame.

This intentionally trades some edge replacement coverage for correctness and stability. The
next improvement should be a more precise portal-local ownership mask, not camera-wide
predictive overdraw.

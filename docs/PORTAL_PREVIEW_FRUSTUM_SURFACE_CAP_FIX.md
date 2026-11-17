# Portal Preview Frustum / Surface / Cap Fix

This pass corrects the previous staged-range portal preview behavior.

## Problem

The previous staged range model still felt wrong in-game:

- distant views could turn the portal into a transparent rectangular hole too early,
- side/context blocks could appear too close to the obsidian frame,
- the deepest preview layers did not reliably hide the normal/source world behind the fake target view.

## Changes

### Portal-frustum volume

The preview volume is now tapered by depth:

- depth 1 stays tight to the connected `minecraft:nether_portal` aperture,
- deeper layers gradually widen sideways/up/down,
- the deepest layer reaches the configured target-side range.

This keeps target-side context available when entering the portal without pasting side blocks next to the frame from a distance.

### Staged surface suppression

`portalPreviewSuppressSurfaceOnlyAtFullRange` was added.

When enabled, the gateway keeps the vanilla purple portal surface visible until the player is close enough for the preview range to reach full width. Once close/in the portal, only the aperture portal blocks are hidden so the deeper target preview can be seen.

### Strong end cap

The fake fade/cap now applies to the deepest preview layers at full depth, not only when the sampled target block is air. This creates an opaque no-client-mod occlusion cap so the player is less likely to see the normal/source world behind the preview tunnel.

## Config defaults changed

```json
"portalPreviewDepthBlocks": 24,
"portalPreviewSuppressSurfaceOnlyAtFullRange": true,
"portalPreviewFadeDepthBlocks": 3
```

Existing shard routing config was preserved.

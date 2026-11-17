# Portal Preview Eye/Aperture Clip Fix

This pass tightens the portal preview illusion so fake target blocks are only shown when they are visible through the actual connected `minecraft:nether_portal` opening from the player's current eye position.

## Problem

The previous preview renderer could draw the fake target pocket behind the portal whenever the player was looking through the opening, but those fake blocks were still ordinary client-side block changes in the local world. From side angles, some of those fake blocks could be seen around the obsidian frame or from the portal side, making the preview feel like copied terrain pasted near the portal instead of terrain visible only through the portal interior.

## Fix

`PortalPreviewManager` now clips each candidate preview block independently:

1. Build the usual target preview volume behind the portal.
2. For every local fake-block position, trace a line from the player's eye to that block center.
3. Intersect that line with the portal plane.
4. Keep the fake block only if the intersection point lies inside the connected nether-portal rectangle.
5. Skip the block otherwise.

This means the fake preview is now controlled by the actual visible aperture, not just by proximity or portal side.

## Refresh behavior

The preview key now includes a coarse view-position/yaw/pitch bucket. This makes the preview update/restore more quickly as the player looks around the portal, preventing stale fake blocks from remaining after a side-angle view change.

The default preview refresh interval was reduced from `1000` ms to `150` ms for better visual responsiveness.

## Notes

This is still a vanilla-client fake block illusion. It is not a true render mask. The gateway can only send per-player block changes, so this clipping is a best-effort approximation of a portal window.

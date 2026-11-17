# Portal Preview Entry Ghost Cone Clip Fix

This patch fixes the entry ghost geometry that made target-world blocks appear to split across the local world or spawn behind/around the player.

## Problem

The entry ghost pass was still behaving like a rectangular slab on the source side of the portal. Even after distance clipping, a stale/locked preview normal could project target-world blocks on the wrong side of the player, and nearby source-side floor blocks could be replaced even when they were not actually part of the view through the portal opening.

This produced a split-looking scene: some local approach blocks became target-world blocks while the rest of the source world remained normal.

## Fix

The entry ghost volume is now stricter:

- Uses the player's current portal-side normal for entry ghost placement.
- Disables entry ghosting if the current side no longer matches the active preview side.
- Requires the player to still be on the source/approach side of the portal plane.
- Keeps a small clear zone around the player's own body/camera so the block under or immediately beside the player is not ghosted.
- Clips each source-side candidate block to the eye-to-portal aperture cone: extending the eye-to-block ray forward must hit the actual nether portal opening.

The target-side preview still uses the locked preview normal for stable front/back selection, but the source-side entry ghost no longer follows stale locked normals across/behind the player.

## Notes

This is still a vanilla-client fake block illusion. It avoids broad local-world replacement and keeps the entry ghost tied to what can plausibly be seen through the portal aperture.

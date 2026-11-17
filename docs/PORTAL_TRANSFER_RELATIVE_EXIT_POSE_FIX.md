# Portal transfer relative exit pose fix

This change fixes two follow-up issues after the fast portal transfer/preload pass:

1. Nether portal transfers could exit on the wrong side/facing direction when the player crossed after moving through the portal plane.
2. The final target position used Paper's safe landing center, which snapped the player to a block center instead of preserving their sub-block position inside the portal opening.

## What changed

`PortalTransferManager` now keeps the collected source `PortalFrameGeometry.Frame` on the detected portal contact.

For Nether portal transfers, the transfer side is now chosen primarily from the player's look direction through the source portal plane, with the old position-based `normalBehind(...)` behavior kept as fallback. This prevents the transfer side from flipping just because the player is already slightly past the middle of the source portal block when the instant transfer triggers.

After the target Paper shard resolves the authoritative destination portal, the gateway remaps the player's source-portal local pose into the resolved target portal surface:

- Preserve lateral offset inside the portal aperture.
- Preserve vertical offset inside the portal aperture.
- Keep Paper's resolved safe exit side/depth instead of inventing a new side.
- Set yaw from the resolved target portal normal so the player faces outward toward the chosen exit side.
- Preserve pitch from the source pose.

Paper still owns portal discovery/creation and safe side selection. The gateway only replaces the final `x/y/z/yaw` with a portal-relative target pose once Paper has returned a valid portal surface.

## Why

A seamless mesh transfer should feel like stepping through one portal surface into the matching target surface. The player should not be snapped to `block + 0.5` unless that is the only safe fallback, and the exit direction should match the side the player intentionally entered from.

## Manual test

1. Place an obvious marker/chest on one side of the target portal.
2. Enter the source portal while facing that side.
3. Confirm the player exits facing the marker/chest side.
4. Repeat while entering at left/right portions of the portal aperture.
5. Confirm the player exits at a matching relative left/right offset instead of always centered on one block.

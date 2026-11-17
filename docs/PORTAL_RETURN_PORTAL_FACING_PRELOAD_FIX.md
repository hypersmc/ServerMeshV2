# Portal Return Portal, Facing, and Preload Fix

This pass follows the portal-preview/transfer feedback after the front/back-side preview pass.

## Changes

- Added `portalTransferPreloadRadiusChunks` to the gateway config.
- Portal transfers now synchronously load a small target chunk radius before `Player#setInstance(...)`.
- If a preview or earlier load has stale target chunks, the gateway attempts to unload/reload the resolved target area before transfer so newly-created Paper portals are visible after crossing.
- Paper portal creation now respects the requested portal side/facing:
  - requested X-side normals create a Z-axis portal
  - requested Z-side normals create an X-axis portal
  - no side falls back to the player's yaw
- Paper returns a yaw based on the side where the player lands so the client faces away from the destination portal opening instead of keeping an arbitrary previous yaw.
- Paper-created Nether portals can now be X-axis or Z-axis instead of always one hardcoded orientation.

## Vanilla client limitation

The short terrain/loading transition on actual dimension change cannot be fully removed for a vanilla client when the gateway changes the client's real dimension type. The preload path only reduces post-transition void/split flashes by ensuring the target chunks are ready before the switch.

## Expected behavior

- Looking through a portal still uses the preview system.
- On actual transfer, Paper may create the destination portal if configured and no nearby portal exists.
- The gateway should reload/preload the target portal chunk so the destination portal is visible immediately after transfer.
- Player yaw should be aligned with the selected portal side.

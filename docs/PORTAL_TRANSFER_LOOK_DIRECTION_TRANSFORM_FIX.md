# Portal transfer look-direction transform fix

This change tightens the portal transfer pose contract after the fast preload work.

## Problem

The previous transfer pose pass preserved a portal-relative landing offset, but it still snapped the player's yaw to the resolved destination portal side normal. That can be wrong for the seamless-preview use case: if a player walks toward a chest or marker visible through the source portal, the post-transfer view should still face that target-side direction instead of facing an arbitrary safe landing side.

## Fix

`PortalTransferManager` now treats yaw as a portal-local direction transform:

1. Detect the source portal face the player is moving/looking through.
2. Decompose the player's source yaw into source portal-local components:
   - through-portal normal component
   - lateral component along the portal aperture
3. Choose the target portal face that corresponds to the same through-portal side for same-axis portals, falling back to Paper's resolved safe side when needed.
4. Rebuild the yaw in the target portal basis.

This preserves the player's intent: looking or walking toward something visible through the portal should keep the player facing that direction after the transfer.

## Notes

- Paper remains authoritative for portal discovery/creation and safe landing fallback.
- The gateway still preserves left/right and vertical offset inside the portal aperture.
- This change does not alter fast preload behavior, preview particles, or biome spoofing. The biome spoof experiment remains removed/scrapped.

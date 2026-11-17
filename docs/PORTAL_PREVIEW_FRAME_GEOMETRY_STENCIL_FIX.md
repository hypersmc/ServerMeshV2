# Portal preview frame geometry / stencil fix

This pass stops treating portal preview as a player-side ghost slab and moves the next step toward an Immersive-Portals-style framed view.

## Changes

- Added `gateway.portal.PortalFrameGeometry` as shared gateway-side portal aperture geometry.
  - Collects the connected `minecraft:nether_portal` aperture from the real gateway instance.
  - Stores axis, aperture blocks, min/max Y, min/max lateral coordinates, center coordinates, and frame key.
  - Provides consistent source-side normal selection for both preview and transfer.
- `PortalTransferManager` now uses the shared aperture/frame collector when detecting a nether portal.
  - The transfer warmup key includes the frame key instead of only the current player block.
  - This avoids changing transfer identity while the player moves between different portal aperture blocks in the same frame.
- `PortalPreviewManager` now delegates source aperture collection to the same shared geometry helper.
- Added stricter frame/stencil clipping for fake preview blocks.
  - The old aperture clip only tested the fake block center.
  - A full cube can still stick out around the obsidian frame even if its center projects through the opening.
  - The new default requires a shrunken body of each preview block to project through the portal aperture.

## New config

```json
"portalPreviewRequireFullBlockApertureFit": true,
"portalPreviewApertureEdgeInsetBlocks": 0.18
```

`portalPreviewApertureEdgeInsetBlocks` shrinks the tested fake block body before projection. A value around `0.15` to `0.25` is intentionally conservative: it reduces block leakage around the frame while still allowing side/floor context when it is actually visible through the portal opening.

## Why this matters

Vanilla clients do not support a real portal stencil/mask. ServerMesh sends fake block changes to one player, and the client renders those as normal cubes. If the renderer sends a block whose center is inside the portal opening but whose face extends outside the frame, the illusion looks like copied target-world blocks are pasted into the source world.

This pass uses the real collected aperture/frame to approximate a stencil: fake target blocks must fit through the portal rectangle from the player eye before they are sent.

## Still not solved here

This does not implement a real shader fog or true modded portal renderer. That still requires client-side rendering support, or a separate server-side particle/display-entity approximation.

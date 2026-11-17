# Portal Preview Owned Mask Air Raycast Fix

This pass fixes two opposite portal preview edge failures seen during the May 17 portal tests:

1. Source-world blocks, especially bookshelves/glowstone/walls at the aperture edge, could still remain visible inside the portal view.
2. When the portal-owned edge mapped to target-side air or missing data, the source block was hidden but the result became a transparent slit where the local/source world could be seen through the portal.

## Design

The preview now separates three decisions more explicitly:

- **Strict target render**: target blocks still render through the real portal aperture/stencil.
- **Interior owned mask**: aperture-edge blocks that are visually inside the portal are owned by the portal view even when the strict stencil rejects them.
- **Target-air fallback**: if an owned coordinate samples target air, the gateway ray-marches deeper into the target scene before falling back to the configured air mask block.

This keeps the current frame/stencil model and does not re-enable source-side entry ghost slabs.

## New / changed config

```json
"portalPreviewFloorVisibleBelowApertureBlocks": 3,
"portalPreviewInteriorEdgeMaskLateralMarginBlocks": 0.22,
"portalPreviewInteriorEdgeMaskVerticalMarginBlocks": 1.5,
"portalPreviewOwnedMaskTargetFillEnabled": true,
"portalPreviewTargetAirRaycastDepthBlocks": 8,
"portalPreviewTargetAirMaskBlock": "minecraft:air"
```

`portalPreviewOwnedMaskTargetFillEnabled` only applies to the safe interior-aperture mask. It does not give broad predictive/local masks permission to paint target blocks outside the frame.

`portalPreviewTargetAirRaycastDepthBlocks` lets the preview fill shallow edge air with a deeper real target block when possible. This prevents local/source slits from showing through when the first mapped target coordinate is air.

`portalPreviewTargetAirMaskBlock` remains `minecraft:air` by default because the desired behavior is still to hide the source block when the target side is truly empty. If this still reveals too much local world in fully-air target corridors, this can be changed later to a subtle fog/mask block.

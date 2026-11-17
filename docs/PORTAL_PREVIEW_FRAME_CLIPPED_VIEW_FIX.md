# Portal Preview Frame-Clipped View Fix

This change backs the portal preview away from the source-side entry ghost slab model.

The entry ghost model tried to fake blocks on the player side of the source portal. That made the preview look more like a world split than an Immersive-Portals-style view, and it could still place fake target blocks around/behind the camera when the player moved or turned.

## New default model

The stable default is now a portal-frame-clipped target view:

- the connected `minecraft:nether_portal` aperture is collected as the source portal frame data;
- the destination Paper portal surface metadata is used as the target frame data when available;
- every fake target-side block is clipped through the source portal aperture from the player's eye;
- side/floor/deeper target blocks can still render, but only if they are actually visible through the portal rectangle;
- the source-side approach/floor is no longer replaced by default.

This is closer to the Immersive Portals visual model for a vanilla-client approximation: the portal acts like a window into a target volume, instead of repainting nearby source-world blocks.

## Config changes

```json
"portalPreviewClipBlocksToEyeAperture": true,
"portalPreviewEntryGhostEnabled": false
```

`portalPreviewEntryGhostEnabled` remains in config as an experimental option, but it is disabled by default because vanilla clients do not provide a true stencil/mask. Fake source-side blocks can easily create split floors or blocks behind the player.

## Remaining limitation

This is still built from per-player fake block changes. A vanilla client cannot render the exact Immersive Portals shader/stencil effect. The goal here is to keep the illusion stable and frame-local while preserving target-side depth, sides, and floor through the aperture.

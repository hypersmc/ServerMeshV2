# Portal Preview Surface and Glass Fog Fix

This pass corrects two regressions from the staged/frustum preview work.

## Aperture / surface suppression

The previous pass kept the vanilla purple `minecraft:nether_portal` surface until the preview range reached full width. In practice that meant the aperture often did not open at all while testing the preview.

The preview now suppresses only the connected portal aperture blocks whenever a preview is active. The obsidian frame and surrounding source-world blocks are not touched. Distant side leakage is still controlled by aperture clipping and staged range/depth, not by leaving the purple portal surface in front of the preview.

Relevant config:

```json
"portalPreviewSuppressPortalSurface": true,
"portalPreviewSuppressSurfaceOnlyAtFullRange": false
```

## Glass/fog fade

The previous fake fade used a solid block cap (`minecraft:black_concrete`), which looked like a wall rather than fog. Without client mods there is no true shader/alpha fog packet, so this now uses a vanilla translucent block illusion.

The deepest preview layers are replaced with `minecraft:tinted_glass` by default. This should read more like a dark glass/fog fade and reduce source-world bleed-through at the far end without becoming a solid black wall.

Relevant config:

```json
"portalPreviewFadeAtMaxDepthEnabled": true,
"portalPreviewFadeDepthBlocks": 4,
"portalPreviewFadeBlock": "minecraft:tinted_glass"
```

If the fade is too dark or too visible, try `minecraft:black_stained_glass`, `minecraft:gray_stained_glass`, or lower `portalPreviewFadeDepthBlocks`.

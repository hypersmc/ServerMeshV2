# Portal preview staged tunnel model

This pass changes the visual-only portal preview from a broad ray-clipped pocket into a staged aperture tunnel.

## Design intent

The preview should look like a small target-dimension tunnel inside the actual vanilla portal opening:

1. When the player is outside and looking through a lit Nether portal, only one target-side block layer is faked behind the portal opening.
2. As the player approaches/enters the portal plane, the preview expands to the configured full depth.
3. After the real dimension transfer completes, the player is in the target dimension and the same preview system flips direction, showing the origin dimension through the portal behind them.

## Important constraints

The preview remains client-side only. It sends fake block changes to the viewing player and does not mutate Paper or the gateway world.

The preview only replaces connected `minecraft:nether_portal` blocks and target blocks projected through that same aperture. It does not remove the obsidian frame or render margins around the portal. This avoids the earlier problem where netherrack appeared around the sides/back of the frame.

## New config

```json
"portalPreviewDepthBlocks": 6,
"portalPreviewOutsideDepthBlocks": 1,
"portalPreviewFullDepthDistanceBlocks": 0.45,
"portalPreviewRampStartDistanceBlocks": 1.6,
"portalPreviewLateralRadiusBlocks": 0,
"portalPreviewHeightBlocks": 0
```

`portalPreviewDepthBlocks` is now the maximum entering/crossing depth.

`portalPreviewOutsideDepthBlocks` is the shallow depth used while the player is still outside the portal.

`portalPreviewFullDepthDistanceBlocks` controls how close to the portal plane the player must be before the full preview depth is used.

`portalPreviewRampStartDistanceBlocks` controls where depth starts increasing from the outside depth.

The lateral/height fields are kept for config compatibility but are no longer used by the aperture-only staged tunnel renderer.

## Known limitations

This still does not render target entities through the portal.

The target-side camera is still based on coordinate-scaled portal-center mapping and same-orientation sampling. A later Paper-backed target portal orientation contract may be needed for perfect portal-to-portal alignment.

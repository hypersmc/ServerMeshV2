# Portal preview staged frustum fix

This pass fixes the portal preview depth model after the first staged-depth toggle.

## Behavior

- `portalPreviewStagedDepthEnabled` is now enabled by default again.
- Preview depth is still anchored to the portal plane, not to the player's position.
- The preview volume now expands left/right and slightly vertically as depth increases, so looking through the portal shows target-world context instead of only the narrow vanilla portal columns.
- The obsidian frame is still not removed.
- Every fake target block is still clipped through the player's actual view aperture, so side-angle leakage should be reduced while allowing correct through-portal left/right visibility.

## Config

Defaults changed:

```json
"portalPreviewStagedDepthEnabled": true,
"portalPreviewLateralRadiusBlocks": 4,
"portalPreviewHeightBlocks": 2
```

The lateral/height settings now mean extra target-world context behind the portal opening, not extra portal frame removal.

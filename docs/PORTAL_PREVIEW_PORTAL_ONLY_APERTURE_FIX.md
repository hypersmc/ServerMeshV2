# Portal Preview Portal-Only Aperture Fix

This pass tightens the portal preview aperture after the expanded aperture pass removed too much of the visible portal structure.

## Behavior

- The preview now hides only the connected `minecraft:nether_portal` blocks on the local aperture plane.
- Obsidian frame blocks are not replaced by the preview manager.
- The wider configured preview volume can still be drawn behind the portal opening, but the real obsidian frame remains in front and naturally occludes it.
- The preview remains per-player client-side fake block state only and is restored when the preview clears.

## Reason

The earlier widened aperture made the preview look like it was cutting out the whole portal frame. The desired effect at this stage is closer to:

1. remove the purple portal surface only;
2. keep the obsidian frame real;
3. draw a target-dimension pocket behind the opening.

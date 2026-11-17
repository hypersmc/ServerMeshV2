# Portal preview portal-anchored depth fix

This change corrects how the portal preview pocket maps its depth.

The preview depth is now explicitly anchored to the portal plane/opening:

- `d = 0` is the visual portal surface itself and is only used for client-side air suppression of `minecraft:nether_portal` blocks.
- `d = 1` samples/renders the first target block immediately beyond the mapped target portal face.
- `d = 6` samples/renders blocks one through six beyond that face.

The previous implementation sampled target depth with an extra `+1` offset. That made a configured depth feel like it was looking at a pocket in front of/around the player instead of the blocks starting at the target portal opening.

The staged depth behavior remains:

- outside the portal: shallow depth, currently `portalPreviewOutsideDepthBlocks`
- entering/crossing the portal: ramps toward `portalPreviewDepthBlocks`

Only the actual connected `minecraft:nether_portal` aperture is used. The obsidian frame remains real and visible.

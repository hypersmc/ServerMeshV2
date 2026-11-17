# Portal Preview Ray Clip Fix

This pass tightens the visual-only portal preview so target-dimension fake blocks are only rendered when the player's actual look ray intersects the connected `minecraft:nether_portal` opening.

Previously the preview activation used a broad near-portal/lateral check. That allowed fake target blocks to remain visible while the player viewed the portal from the side of the obsidian frame, making the preview look pasted onto/around the portal.

## Behavior

- The obsidian frame remains real and visible.
- Only the connected vanilla portal blocks are suppressed/replaced for the preview aperture.
- Target preview blocks are only drawn while the player's view ray hits the portal opening rectangle.
- Side-angle views that do not look through the opening clear the preview and restore captured local blocks.

## Config

```json
"portalPreviewRequireLookRayHitPortalOpening": true,
"portalPreviewRayMarginBlocks": 0.05
```

Keep the ray margin small. Larger values intentionally make the preview more permissive but can allow side-view leakage again.

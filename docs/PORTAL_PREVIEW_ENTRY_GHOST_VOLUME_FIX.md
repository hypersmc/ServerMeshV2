# Portal preview entry ghost volume fix

This patch keeps the portal preview as a portal-window illusion from a distance, but adds a close-range source-side ghost volume while the player is entering the portal.

## Problem

The previous staged frustum rendered the destination world deeper behind the portal and eventually expanded sideways/up/down, but the immediate blocks on the player's side of the portal remained source-world blocks. When the player stood close to the frame, the view looked like a target-world rectangle pasted behind the portal while the approach floor/walls near the player still belonged to the origin world.

## Change

`PortalPreviewManager` now adds a small, distance-gated entry ghost volume:

- distant views stay aperture-clipped and do not render side/context blocks around the frame;
- close/in-portal views still render the normal target-side frustum behind the portal;
- close/in-portal views also project a short target-side volume back toward the player, replacing nearby source-side blocks client-side only;
- the obsidian frame remains real and is not part of the ghost volume;
- the purple `minecraft:nether_portal` aperture is still hidden while preview is active.

The ghosted source-side positions are restored like the rest of the per-player preview when the preview clears or shrinks.

## New config

```json
"portalPreviewEntryGhostEnabled": true,
"portalPreviewEntryGhostDepthBlocks": 4,
"portalPreviewEntryGhostFullDistanceBlocks": 0.75,
"portalPreviewEntryGhostRampStartDistanceBlocks": 2.75
```

`portalPreviewEntryGhostDepthBlocks` controls how far back toward the player the target-world illusion may replace source-side blocks. The full/ramp distances control when this starts, so the effect does not appear from far away.

## Notes

This is still a fake per-player block preview. It does not mutate Paper or gateway authoritative state. It is separate from real portal transfer and from any future particle/display-entity fog overlay work.

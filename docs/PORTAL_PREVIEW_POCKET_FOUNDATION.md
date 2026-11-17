# Portal Preview Pocket Foundation

This pass adds the first visual-only portal preview system for ServerMeshV2.

## Scope

This is intentionally not a new authoritative world model. The authoritative portal behavior remains:

1. The gateway detects real vanilla portal blocks.
2. Paper resolves the target portal/destination through `/portal/resolve`.
3. The gateway transfers the player into the target mesh dimension.

The preview is only a per-player visual illusion layered on top of that flow.

## New gateway class

- `com.servermesh.gateway.portal.PortalPreviewManager`

The manager tracks active previews per player and sends `BlockChangePacket` values only to that player. It never mutates the gateway Minestom instance and never mutates the Paper world.

## Current preview behavior

The first pass supports Nether portals only.

When a player is near a lit Nether portal:

1. The gateway finds the closest `minecraft:nether_portal` block in the player's current mesh dimension.
2. It computes the target dimension using the same overworld/Nether mapping as portal transfer.
3. It selects the target shard by strict `dimension + bounds` ownership.
4. It fetches target chunk snapshots from the target Paper shard.
5. It sends fake client-only block changes to the viewer:
   - portal face blocks are temporarily shown as air to suppress the purple surface
   - a small target-dimension block pocket is mapped behind the portal face
6. When the player moves away, disconnects, or transfers dimension, the preview is cleared by resending the real local gateway blocks.

## New gateway config

```json
"portalPreviewEnabled": true,
"portalPreviewDebug": false,
"portalPreviewSearchRadiusBlocks": 4,
"portalPreviewDepthBlocks": 4,
"portalPreviewLateralRadiusBlocks": 2,
"portalPreviewHeightBlocks": 5,
"portalPreviewRefreshMillis": 1000
```

## Safety rules

- Preview blocks are visual-only.
- Preview blocks are not stored in chunk snapshots.
- Preview blocks are not written to Paper.
- Preview blocks are restored from the local gateway instance when the preview ends.
- If the target dimension shard is unavailable or unowned, the preview is cleared.

## Known limitations

- End portals are not previewed yet.
- Preview volume orientation is approximate and uses the nearest detected portal block.
- Fake target entities are not previewed yet.
- Interaction safety for preview-only blocks is still a later phase.
- Portal frame/shape detection is intentionally simple in this first pass.

## Next work

1. Improve portal plane detection so the whole portal rectangle is discovered instead of centering around one nearest block.
2. Track preview volumes in `BlockInteractionRouter` and cancel/reroute clicks inside visual-only preview areas.
3. Add target-dimension fake entity previews.
4. Add End portal/gateway-specific visuals.


## Surface restore follow-up

See `PORTAL_PREVIEW_SURFACE_RESTORE_FIX.md`. The preview now keeps the vanilla portal surface visible by default (`portalPreviewSuppressPortalSurface=false`) and restores captured original client-visible blocks when clearing fake preview state.


## Surface and target mapping update

See `PORTAL_PREVIEW_SURFACE_TARGET_MAPPING_FIX.md` for the follow-up change that suppresses the actual portal surface and samples target blocks using a non-mutating Paper portal resolve.


## Follow-up aperture/mapping refinement

See `PORTAL_PREVIEW_APERTURE_MAPPING_FIX.md` for the later refinement that expands the preview aperture, anchors preview sampling to the mapped portal center, and samples one block past the target portal surface.

## 2026-05-15 portal-only aperture correction

See `PORTAL_PREVIEW_PORTAL_ONLY_APERTURE_FIX.md`.

The preview aperture should only replace real `minecraft:nether_portal` blocks. It should not cut out the obsidian frame or surrounding blocks. Wider preview sampling may still happen behind the opening, but the real frame must remain visible and restore-safe.

## Ray-clipped activation update

The preview now requires the player's look ray to intersect the connected vanilla Nether portal opening before target-dimension fake blocks are drawn. This prevents preview blocks from being visible around the side of the obsidian frame when the player is not actually looking through the portal.

## Eye/aperture clipping update

A later pass added per-block clipping against the player's actual eye ray through the portal aperture. Fake target blocks are now only sent if the line from the player's eye to the fake block center intersects the connected nether-portal rectangle. This reduces side-view leakage where fake preview blocks could appear around the obsidian frame.


## Update: staged tunnel model

See `PORTAL_PREVIEW_STAGED_TUNNEL_MODEL.md`. The preview now renders only through the connected nether-portal aperture, starts shallow while the player is outside, expands while entering/crossing, and then naturally flips direction after dimension transfer so the origin dimension can be shown behind the player.

## Portal-anchored depth correction

`portalPreviewDepthBlocks` is measured from the portal plane, not from the player. A depth of 6 means the first six blocks immediately beyond the mapped target portal face. The preview should not shift forward based on the player's current position.

## Target portal anchored preview update

Portal preview target sampling now uses Paper-returned destination portal surface metadata when available. This makes the preview depth originate from the destination portal itself instead of from the player's current/source position or from the raw coordinate-scaled target center.

- 2026-05-15: Added portal preview front/back side metadata so source and destination portal sides are explicit. See docs/PORTAL_PREVIEW_FRONT_BACK_SIDE_FIX.md.

## Follow-up: facing and biome protocol

See `PORTAL_FACING_AND_BIOME_PIPELINE_FIX.md` for the explicit portal axis/side contract and chunk biome snapshot pipeline added after the staged tunnel model.

- Added staged frustum rendering: preview depth is portal-anchored, staged depth is enabled by default, and fake target blocks expand left/right behind the aperture while still clipping through the real portal opening. See `PORTAL_PREVIEW_STAGED_FRUSTUM_FIX.md`.

## Portal-locked view behavior

A later fix added a portal keep-alive zone so the preview does not disappear when the player looks down or slightly away while still standing in the valid portal viewing/entry zone. The visual preview is now more portal-anchored and less crosshair-anchored.
- 2026-05-15: Added source-side anchored front/back preview fix; preview side now follows source portal face, while real transfers keep Paper safe landing side. See PORTAL_PREVIEW_SOURCE_SIDE_ANCHOR_FIX.md.

# Portal preview target portal anchor fix

This pass fixes the preview still feeling tied to the player's current/source-side placement instead of to the destination portal.

## Problem

The preview depth was measured from the local portal plane, but the target sampling still used the coordinate-scaled source portal center unless Paper only validated the target. If the real destination portal was created or found slightly away from that scaled point, the preview sampled the wrong target blocks. When the wrong target blocks were air, the player saw the current/source world through the cleared portal opening.

## Fix

`PortalResolveResponse` now optionally carries destination portal surface metadata from the real Paper adapter:

- portal axis
- portal min/max Y
- portal min/max lateral coordinate
- portal center X/Z

`PaperPortalService` fills this metadata when it finds or creates a Nether portal.

`PortalPreviewManager` now uses that Paper-provided destination portal surface as the target anchor when present. Preview depth is mapped as:

- local source portal block + depth behind the source portal
- destination portal block + the same depth on the Paper-resolved landing side of the destination portal

So depth 1 means the first block beyond the destination portal, and depth 6 means the sixth block beyond the destination portal, anchored to the destination portal instead of the player position.

## Notes

The preview is still client-side fake block state only. It does not mutate the Paper world or gateway world.

When the target Paper shard has no existing portal and preview resolves with `allowCreate=false`, there may be no portal metadata. In that case the preview falls back to the coordinate-mapped target position until a real transfer creates or finds a destination portal.

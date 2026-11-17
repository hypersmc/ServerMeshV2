# Portal preview entry ghost behind-player fix

This patch corrects the close-range entry ghost volume used by `PortalPreviewManager`.

## Problem

The previous entry ghost pass projected the full configured source-side ghost depth from the portal plane toward the player-facing side. When the player was close to the portal, that full depth could extend past the player's current position. The result was target-world fake blocks appearing behind the camera/player instead of only between the player and the portal.

The volume builder also recomputed the preview normal while the update path already had a side-locked source normal. That could make the source-side ghost volume disagree with the resolved target-side preview during near-plane movement.

## Fix

- `buildVolume(...)` now receives the side-locked `sourceNormal` chosen by the update path.
- Entry ghost candidate blocks are filtered with `isEntryGhostBlockBetweenPlayerAndPortal(...)`.
- The filter keeps source-side ghost blocks only when their center is between the player and the portal plane.
- If the player has crossed to the target side of the locked normal, the old source-side entry ghost volume is no longer drawn behind them.

This preserves the intended close-range ghosting while preventing the configured entry ghost depth from spawning target-world blocks behind the player.

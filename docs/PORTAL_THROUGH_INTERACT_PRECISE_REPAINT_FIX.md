# Portal through-block interact precise repaint fix

This patch fixes a visual refresh problem in the first through-portal block interaction pass.

## Problem

Through-portal buttons and levers were routed to the correct Paper shard, but the client-side portal preview refreshed too broadly after the interaction:

- the local portal frame/source-world block could briefly appear and disappear,
- levers could visually vanish from the preview,
- buttons could stay visually powered even after Paper released them.

The previous refresh path invalidated/restored the whole active preview for simple interactables. That is appropriate for some placement/break correction cases, but it is too destructive for a one-block target-side state change.

## Fix

Simple through-portal `INTERACT` mutations now use a precise repaint path:

1. Keep the existing active preview and interaction map intact.
2. Repaint only the clicked preview coordinate from the authoritative target-side chunk snapshot returned by Paper.
3. Schedule a few short exact-coordinate repaints to catch delayed target-state propagation.
4. For buttons, schedule additional exact-coordinate repaints through the vanilla button release window.

The exact repaint fetches only the mapped target block and sends a single `BlockChangePacket` for the source-side fake preview coordinate. It does not restore the local source block or invalidate the whole portal preview.

## Notes

- Placement and breaking still use the broader prediction/preview refresh path because they can change adjacent blocks and require client prediction cleanup.
- This only changes visual repaint behavior. Paper remains authoritative for the actual button/lever/openable state.

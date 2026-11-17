# Portal Preview Entry Ghost Strict Clip Fix

This change fixes the entry ghost volume continuing to appear behind the player/camera while walking into or through a portal.

## Problem

The prior entry ghost clipping only limited the configured source-side ghost volume by a loose margin. Two issues remained:

1. The preview key did not include the player-position-dependent entry clipping state. Moving forward could change which blocks should be ghosted, but the preview key could stay unchanged. Stale fake blocks could remain client-side behind the player.
2. The side-lock for `sourceNormal` could remain active after the player had moved through the portal plane. That made the target-side preview volume continue to render on the old side of the plane, which could appear behind/around the player.

## Fix

- Entry ghost blocks are now clipped strictly to the segment between the player and the portal plane.
- The old behind-player tolerance was removed.
- The preview key now includes an entry-ghost distance bucket so moving through the approach volume invalidates stale client-side blocks.
- Stale preview blocks are restored even when the high-level preview key is otherwise unchanged.
- The source-side normal lock is released once the player crosses through the portal plane relative to the locked normal.

## Notes

This does not change authoritative Paper state. It only changes which fake `BlockChangePacket` preview blocks are sent to the individual gateway player.

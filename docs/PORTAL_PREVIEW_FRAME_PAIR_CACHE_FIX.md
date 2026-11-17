# Portal preview frame-pair/cache fix

This pass tightens the portal preview model around a stable source-frame to target-frame transform and reduces visible update latency.

## What changed

- Preview target-face selection now trusts the non-mutating Paper `/portal/resolve` response normal instead of re-deriving the target face in the gateway from the current player/camera position.
  - Paper already receives the source portal axis and source-side normal.
  - For preview requests (`allowCreate=false`), Paper returns the requested compatible target portal face rather than the safe landing side used for real transfer.
  - This prevents the preview from jumping between target faces as the player moves or rotates around the source frame.

- Source/target aperture mapping now uses the actual center of the source and target portal frames.
  - The previous integer-center mapping was easy to offset by one block for even-width apertures or mismatched source/target portal rectangles.
  - Target sampling is now computed from source portal local lateral/vertical offsets and mapped onto the target portal local frame.

- Added lightweight preview caches:
  - `portalPreviewResolveCacheMillis` caches the Paper portal resolve result for the same source frame, target frame, and source-side normal.
  - `portalPreviewSnapshotCacheMillis` caches the target chunk snapshots used by the preview renderer for a very short time.

- Reduced the default preview refresh interval from 150 ms to 50 ms and removed the hard 100 ms internal minimum.

## Why preview updates felt delayed

The preview path was doing synchronous work inside the player movement update path:

1. Detect/collect source portal frame.
2. Resolve the target Paper portal via `/portal/resolve`.
3. Fetch every target chunk snapshot touched by the preview volume.
4. Build fake block packets and send them to the player.
5. Throttle repeat renders with `portalPreviewRefreshMillis`.

That meant the preview could visibly lag behind player movement/rotation, especially when the target side touched several chunks or when the resolve/snapshot HTTP calls took a few frames. The new short-lived caches do not change authority: Paper remains the source of truth, but the preview no longer repeats the same resolve and chunk snapshot fetch every tiny movement step.

## Remaining limitation

This is still a vanilla-client fake-block illusion. It is not a real shader/stencil portal like Immersive Portals. The closest stable model is a frame-clipped target-world view whose geometry is tied to the source and target portal frames.

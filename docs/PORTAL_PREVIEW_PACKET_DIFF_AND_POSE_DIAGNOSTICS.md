# Portal preview packet diff and pose diagnostics

## Why this pass exists

Projected-player calculations and isolated node polling were already fast, but player movement could still become laggy when one viewer moved very close to a portal. At close range the portal preview changes more aggressively and previously resent the whole fake block frame, plus repeated portal-surface masks, on frequent movement updates.

That traffic shares the viewer's connection with projected-player movement packets. Even when the projection loop itself takes less than a millisecond, a large stream of unchanged block packets can make the fake player appear stepped or delayed.

## Changes

### Final-state block diff

`PortalPreviewManager` now stores the final client-side fake block state for each active preview coordinate.

On refresh it:

1. Builds the next complete preview frame.
2. Restores only coordinates no longer owned by the preview.
3. Compares the final next block against the previous fake block.
4. Sends only coordinates whose fake state changed.
5. Sends nothing when the rebuilt frame is identical.

Duplicate build entries are collapsed with last-entry-wins semantics, preserving the intended late aperture-mask result.

Config:

```json
"portalPreviewPacketDiffEnabled": true
```

### Portal-surface mask throttling

The portal aperture mask is no longer resent for every high-frequency player movement update. It is retained as a low-frequency keepalive so unrelated chunk/block refreshes can still be corrected without flooding the client connection.

Config:

```json
"portalPreviewSurfaceMaskKeepAliveMillis": 500
```

### Diagnostic split

With `portalThroughEntityProjectionDebug` enabled, logs now separate player pose behavior:

- `poseUpdates`: completed projected-player movement updates.
- `playerUnchanged`: player poses skipped because position/rotation stayed inside configured epsilon.
- `playerCoalesced`: a newer pose replaced an older pending pose while a teleport was still in flight.
- `attachRetries`: projected-player movement had to reattach/recover.
- `entityUnchanged`: unchanged non-player projected entities.

A second compact line reports portal-preview traffic:

- `refreshes`
- `considered`
- `changed`
- `unchanged`
- `restored`
- `noops`
- `batches`
- `blockPackets`
- `maskKeepalives`
- `maskSuppressed`

## Interpreting the result

When both players are looking through a portal, a healthy stable preview should show many `unchanged` blocks, comparatively few `changed` blocks, and some `noops`. `blockPackets` should be far below `considered`.

If close-range movement still lags:

- High `playerCoalesced` suggests `Entity#teleport` completion is the limiter.
- High `changed`/`blockPackets` suggests portal geometry genuinely changes heavily near the plane.
- High `attachRetries` suggests the projected player is becoming detached/recreated.
- Low values for all of those suggest the delay is farther downstream in client packet processing or the Minestom entity update path.

## Preserved behavior

This pass does not replace the working fake-player rendering/movement path. It also leaves portal transfer, block interaction, preview geometry, particles, node-query isolation, and live-player authority deduplication intact.

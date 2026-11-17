# Portal preview transfer cache/prewarm fix

This build adds the second half of the fast portal path: using preview-time work during the real crossing.

## Problem

The previous fast transfer build removed most blocking behavior at the moment of portal crossing, but the gateway still normally resolved the target portal only after the player physically entered the portal block.

That meant the entry path could still do repeated work that the preview path had already done:

- resolve the destination portal,
- ask the target Paper shard for the destination surface,
- start target prewarm,
- then attach the player.

## Change

`PortalPreviewManager` now keeps a short-lived per-player transfer hint while a valid portal preview is active.

The hint contains:

- source dimension,
- target dimension,
- source portal frame key,
- source portal side/normal,
- source portal axis,
- target shard owner,
- Paper's non-mutating resolved target portal response.

`PortalTransferManager` now checks this hint before calling `/portal/resolve` for the physical transfer.

If the hint is still valid, matches the exact source portal/side the player is entering, and the target shard is online, transfer uses the cached Paper result immediately. If not, it falls back to the direct authoritative resolve path.

## Config

New gateway config values:

```json
"portalPreviewTransferCacheEnabled": true,
"portalPreviewTransferCacheTtlMillis": 5000,
"portalPreviewTransferResolveRefreshMillis": 1000,
"portalPreviewTransferBackgroundPrewarmEnabled": true
```

## Notes

- This does not change the working portal-relative exit offset or look-direction transform.
- This does not reintroduce biome spoofing.
- Cached preview resolve data is only a hint. The transfer path still validates target ownership and shard health.
- If no valid preview hint exists, the existing direct transfer behavior is unchanged.
- Gateway transfer logs now include `resolve=preview-cache` or `resolve=direct-resolve` to make it visible whether the cache was used.

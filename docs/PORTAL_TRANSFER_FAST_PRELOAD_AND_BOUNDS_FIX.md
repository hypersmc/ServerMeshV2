# Portal transfer fast preload and bounds hardening

This change targets two related portal problems:

1. Survival Nether portal entry felt like a 3-4 second wait.
2. Gateway logs spammed many `chunk is outside shard bounds` errors from the Nether shard while transferring/streaming.

## Transfer timing

The gateway no longer defaults survival/adventure Nether transfers to a vanilla-style 4 second warmup. `netherPortalWarmupMillis` now defaults to `0` in `configs/gateway.json` so ServerMesh mesh crossings can be tested as instant transfers.

The old transfer preload path also did too much blocking work before moving the player:

- target shard prewarm request
- fixed sleep
- full shard cache invalidation
- synchronous snapshot/load for the whole preload radius
- normal full-radius streamer update before `setInstance`

That was safe but slow. The new fast path:

- sends target Paper `/prewarm` as before,
- does not sleep by default,
- does not invalidate the whole target shard cache by default,
- requests only the target center chunk with a short timeout,
- moves the player,
- starts normal full-radius streaming after attach,
- continues the surrounding preload radius in the background.

New config fields:

```json
"portalTransferBlockingPreloadEnabled": false,
"portalTransferBackgroundPreloadEnabled": true,
"portalTransferCenterChunkLoadTimeoutMillis": 120,
"portalTransferInvalidateTargetShardBeforePreload": false
```

Set `portalTransferBlockingPreloadEnabled` back to `true` only if you want the old safer-but-slower behavior for debugging.

## Bounds spam

The gateway overlap warning for `west` and `overworld-main-east` is expected for the current test config because both are in `minecraft:overworld`; it does not apply to `minecraft:the_nether`.

The repeated Nether errors mean the target Paper adapter rejects chunk coordinates that the gateway route says the Nether shard should own. This usually means the Paper adapter config bounds do not match the gateway route. For example, a Nether adapter copied from the east overworld config may still have:

```yaml
bounds:
  minX: 0
```

That would reject negative chunks like `-3,-1`. The Nether Paper adapter should use full test bounds if it is meant to own the whole Nether test layer:

```yaml
shardId: nether-main-east
dimension: minecraft:the_nether
controlPort: 25612
bounds:
  minX: -30000000
  maxX: 30000000
  minZ: -30000000
  maxZ: 30000000
```

Paper adapter health now includes its configured bounds so this mismatch is easier to see.

The gateway chunk generator now throttles repeated outside-bounds errors to one message every 5 seconds per shard/dimension instead of logging every chunk.

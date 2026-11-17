# Portal world-type toggle, transfer prewarm, and premade portal command

This update is a test-focused portal iteration.

## Client dimension/world-type switching toggle

Added gateway config:

```json
"clientDimensionTypeSwitchingEnabled": false
```

When false, the gateway still tracks ServerMesh dimensions internally, but all client-facing Minestom instances use the overworld client dimension type. This is useful while debugging the portal preview and prewarm path because it avoids the vanilla dimension transition/loading screen caused by changing the client's actual dimension type.

Set it back to true when testing the final real Nether/End client behavior.

## Portal transfer prewarm

Portal transfer prewarm now does more than `Instance#loadChunk`:

1. Sends `/prewarmChunks` to the target Paper shard.
2. Waits briefly using `portalTransferPreloadWaitMillis`.
3. Invalidates the gateway chunk cache for the target shard.
4. Synchronously requests target chunk snapshots for each owned chunk in the preload radius.
5. Unloads/reloads the target gateway chunks so Minestom generation uses the fresh snapshots before `setInstance`.

New config:

```json
"portalTransferPreloadWaitMillis": 250
```

This is intended to reduce the delay where chunks only start appearing after the player enters the destination dimension.

## Premade portal test command

Added Paper command:

```text
/servermeshpaper testportal [x y z] [axis=x|z]
/servermeshpaper testportal clear [x y z] [axis=x|z]
```

The command builds a deterministic Nether portal frame with active portal blocks and side-marker scenery on both sides. Run it on the overworld Paper server and the Nether Paper server at the linked/expected coordinates to make preview front/back and depth tests easier.

The command publishes live block deltas and clears the Paper chunk snapshot cache after generation.

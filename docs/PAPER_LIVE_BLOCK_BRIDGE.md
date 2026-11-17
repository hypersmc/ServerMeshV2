# Paper live block bridge

This build adds the first Paper -> gateway live world update path.

Before this build, the gateway could request Paper chunk snapshots and could route gateway-originated block mutations into Paper. That proved that the gateway could change the Paper world, but Paper/world/plugin-originated changes were only visible after a chunk refresh.

Now the Paper adapter listens for real Paper block changes and pushes a small `BLOCK_DELTA` message over the persistent transport:

```text
Paper block/plugin/world change
  -> Paper adapter marks chunk snapshot cache dirty
  -> Paper adapter pushes /block/delta over persistent transport
  -> Gateway validates the owning shard
  -> Gateway updates its client-facing instance
  -> Nearby gateway-connected players receive BlockChangePacket
```

## Config

Paper adapter:

```yaml
liveBlockDeltas:
  enabled: true
  debug: false
```

Gateway:

```json
"paperLiveBlockBridgeEnabled": true,
"paperLiveBlockBridgeDebug": false
```

## Test

1. Start the gateway.
2. Start a Paper shard with `ServerMeshPaperAdapter` and persistent transport enabled.
3. Stand on/near the Paper-owned side from the gateway client.
4. Change a block inside the Paper shard from the Paper console or a Paper-side plugin.
5. The gateway client should see the block update without reconnecting and without waiting for a full chunk reload.

A simple manual test is to run a Paper-side command/plugin that changes a block in the configured shard bounds. The adapter also pushes deltas for gateway-originated `/block/mutate` results, which keeps all nearby gateway viewers in sync.

## Current limitations

- This is a single-block delta bridge, not a bulk edit protocol yet.
- Large plugin/world edits should later be batched into chunk/section delta messages.
- Chunk snapshots are still HTTP/request-based; live block deltas are persistent-push based.
- Normal Bukkit player events are still not fully represented because the real client is connected to the gateway, not directly to Paper.

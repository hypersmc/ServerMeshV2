# Portal dimension offline cleanup compile fix

This fixes the first follow-up compile issue after the portal dimension lifecycle hardening pass.

## Compile fix

`ShardHealthMonitor` schedules dimension cleanup work with Minestom `scheduleNextTick(...)`. The callback parameter is typed as `Instance`, not `InstanceContainer`, so helper methods that inspect loaded chunks/players now accept `Instance`.

Fixed errors:

```text
incompatible types: net.minestom.server.instance.Instance cannot be converted to net.minestom.server.instance.InstanceContainer
```

## Nether/offline cleanup behavior

The previous strict owner-only cleanup could miss stale Nether chunks if they had been loaded earlier through the old nearest/fallback ownership path, or if the configured dimension bounds no longer considered those columns owned.

Offline/recovering cleanup now uses a broader blanking rule:

- if a chunk is strictly owned by the offline shard, blank it;
- if no strict owner exists but the dimension fallback owner is the offline shard, blank it too.

This broader rule is used only for client-side empty replacement when a shard is unavailable. Live refresh still uses strict ownership before asking Paper for chunk snapshots, so the gateway should not resume `/chunkSnapshot` calls for chunks outside shard bounds.

## Intent

Overworld and Nether shard shutdown should now behave consistently from the player perspective: visible columns backed by an unavailable shard are rewritten as empty fallback columns in that same mesh dimension, instead of leaving stale Nether terrain on screen.

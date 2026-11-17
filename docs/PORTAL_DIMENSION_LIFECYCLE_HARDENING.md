# Portal Dimension Lifecycle Hardening

This pass hardens the first portal/dimension transfer foundation after testing with a real Nether Paper adapter.

## Problem observed

When a Nether shard was stopped and restarted, the gateway could emit repeated chunk snapshot requests such as:

```text
live replacement for shard nether-main-west chunk -6,-8 after online failed: HTTP 404 ... chunk is outside shard bounds
```

This happened because shard recovery/live replacement was still based around a single gateway instance and used nearest-shard fallback routing when deciding which chunks to refresh. With dimensions enabled, that can accidentally ask a shard to refresh chunks that are only near a player visually, but outside that shard's configured `dimension + bounds` ownership.

## Changes

- `ShardHealthMonitor` is now dimension-instance aware.
- Offline/online replacement now operates on the gateway instance for the shard's own dimension.
- Recovery refresh only includes chunks strictly owned by that shard in that dimension.
- Player interest refresh only considers players in the same mesh dimension as the shard being recovered.
- `RegionDirectory` now exposes strict lookup helpers:
  - `ownerForBlockIfInBounds(...)`
  - `ownerForChunkIfInBounds(...)`
- `MeshChunkGenerator` now leaves unowned chunks empty instead of asking the nearest shard and producing Paper 404 spam.
- Portal transfer target selection now requires the requested and Paper-resolved destination to be inside configured shard bounds.
- Portal transfer clears the player's cached interest windows during dimension transfer/rollback so stale dimension windows do not suppress target streaming.

## Intent

Nearest-shard fallback is still available for some legacy movement/authority paths, but streaming/recovery/portal-transfer paths must fail closed when no configured shard owns the exact dimension position. This prevents Nether/End and overworld data from being mixed and avoids asking Paper nodes for chunks outside their declared authority.


## Follow-up compile/offline cleanup fix

See `PORTAL_DIMENSION_OFFLINE_CLEANUP_COMPILE_FIX.md` for the Minestom `Instance` callback compile fix and the broader offline blanking rule used for stale Nether fallback chunks.

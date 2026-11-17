# Portal Dimension Offline Cleanup Compile Fix 2

## Problem

The previous offline cleanup pass accidentally treated `RegionDirectory.ownerForChunk(...)` as if it returned an `Optional<ShardRoute>`:

```java
return directory.ownerForChunk(shardDimension, chunkX, chunkZ)
        .filter(owner -> owner.shardId().equals(shard.shardId()))
        .isPresent();
```

`ownerForChunk(...)` intentionally returns a fallback `ShardRoute`, so this failed Maven compilation with:

```text
cannot find symbol: method filter(...)
location: class com.servermesh.common.routing.ShardRoute
```

## Fix

The fallback owner is now read directly and compared against the offline shard id:

```java
ShardRoute fallbackOwner = directory.ownerForChunk(shardDimension, chunkX, chunkZ);
return fallbackOwner.shardId().equals(shard.shardId());
```

This preserves the intended offline-only behavior:

- strict owned chunks are blanked normally;
- stale chunks that previously came from nearest/fallback ownership are also blanked if the same offline shard would be selected;
- live refresh still uses strict ownership before asking Paper for `/chunkSnapshot`, so out-of-bounds 404 spam should remain avoided.

# Paper world streaming hardening

This build focuses on making Paper-backed shards less fragile when streaming normal-height Minecraft worlds.

## Auto world height

The Paper adapter now accepts `auto` for chunk snapshot height:

```yaml
snapshotMinY: auto
snapshotMaxY: auto
```

At runtime this clamps to the loaded Paper world's actual min/max height, for example `-64..319` on modern normal worlds. Flat test worlds can still use a smaller range such as `0..96` to reduce payload size.

## Adapter-side chunk snapshot cache

Full-height Paper chunks are expensive to scan and serialize. The adapter now caches semantic chunk snapshots by `(chunkX, chunkZ)`:

```yaml
chunkSnapshotCache:
  enabled: true
  ttlMillis: 30000
  maxEntries: 768
  buildDuringPrewarm: false
```

Behavior:

1. First `/chunkSnapshot` request builds a snapshot from the Paper world.
2. Later requests reuse the cached snapshot.
3. Paper-side block changes mark the chunk dirty.
4. Mesh-originated `/block/mutate` also marks the chunk dirty.
5. A dirty or expired cache entry is rebuilt on the next request.

The `/health` response includes cache counters:

```json
{
  "chunkCacheEntries": 128,
  "chunkCacheHits": 900,
  "chunkCacheMisses": 128,
  "chunkCacheDirtyInvalidations": 4
}
```

## Dirty tracking

The adapter currently marks cached chunks dirty from:

- `BlockPlaceEvent`
- `BlockBreakEvent`
- `EntityChangeBlockEvent`
- ServerMesh `/block/mutate`

This is still not exhaustive. More events should be added later for full Paper/plugin correctness, such as block spread, fluid changes, tree growth, explosions, redstone/physics-heavy updates, WorldEdit-style mass edits, and plugin-specific APIs.

## Still not final transport

The adapter still returns JSON snapshots over HTTP. Caching makes this less painful for normal worlds, but the final mesh transport should still become a persistent binary/subscription protocol.

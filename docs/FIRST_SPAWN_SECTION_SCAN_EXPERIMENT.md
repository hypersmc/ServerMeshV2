# 0.2.6.3 — first-spawn Paper capture experiment (PR #6)

## Observations, not assumptions

The initial world spawn at an online shard previously took around 6–7 seconds
from `configuration-entered` to `first-spawn`. A second login into an already
warm gateway instance took 141 ms. The 0.2.6.2 diagnostic capture showed that
the server-side Minestom effective view radius is **8 chunks**, despite the
client reporting a setting of 32 after configuration; an initial 17×17 window
has **289 chunks**. Those facts do not prove whether the cold delay is Paper
chunk loading, snapshot capture, network, gateway apply/lighting, or a
combination.

Reading the exact Minestom `2025.07.14-1.21.7` source confirmed that
`Player.setInstance` requests all chunks within the effective view radius and
waits for the requests to settle before emitting the initial
`PlayerSpawnEvent`. Accelerating the per-chunk work is therefore a sensible
experiment, but a faster `first-spawn` has to be observed on the hosted test
rather than claimed from compilation.

## Targeted optimization

The Paper adapter previously visited every block Y in each uncached snapshot,
calling `chunk.getBlock(...)` for **all** blocks including empty sky sections.

The new default `chunkSnapshotCache.skipEmptySections: true` captures an
in-memory Bukkit `ChunkSnapshot` on Paper's existing synchronous chunk
capture thread. It checks `isSectionEmpty(sectionIndex)` to skip all-air
vertical sections entirely, and uses the snapshot palette's `getBlockType`
to avoid creating live Bukkit block objects for air cells in nonempty
sections. For non-air blocks, the adapter still reads live `BlockData` and
block entities, and still samples the complete biome height range.

The binary protocol, chunk cache/invalidation rules, native TCP request cap
(32 per shard), client view distance, and gateway stream radius are unchanged.
This is **not yet** the future section-based network wire format or delta
streaming.

The section index is *relative to the world's minimum block Y* (e.g., index
0 represents Y=-64..-49 in a modern Overworld). Snapshot height bounds are
clipped independently, so custom min/max Y configurations remain supported.
Unit tests cover those cases plus Nether heights, caves and all-air ranges.

### Rollback

Paper adapter `config.yml`, on **both East and West**:
```yaml
chunkSnapshotCache:
  enabled: true
  ttlMillis: 30000
  maxEntries: 768
  buildDuringPrewarm: false
  skipEmptySections: true  # change to false to use the original full-Y scan
```

If the key is absent, `true` is the default in 0.2.6.3. Set `false`
and restart the Paper adapter to restore the prior capture algorithm without
rolling back the rest of ServerMesh or changing shared TCP protocol versions.

The adapter emits a bounded summary after every **128 uncached captures**:
```text
snapshot scan shard=east mode=section-aware built=128 avgCaptureMs=... avgSkippedYLayers=... avgProbedBlocks=... cacheHits=... cacheMisses=...
```
Capture timings include section lookup, block/block-entity extraction, and
biome sampling, but exclude network encoding/transmission and minestom-side
chunk generation/lighting. Build and probe counts are cumulative since adapter
start; the log is not emitted for cache hits.

## Practical hosted validation

1. Stop all servers before replacing JARs. Deploy the full matched 0.2.6.3
   build; keep the current native chunk and Mojang-auth settings.
2. Leave `chunkStreamDiagnosticsEnabled: true` on the gateway for this
   comparison. Keep radius and transport settings the same.
3. Log in once on East or West after starting both Paper nodes, then
   reconnect once without moving to observe the warm-cache path. No need to
   repeatedly run long movement courses.
4. Collect `login-stage`, `chunkdiag summary`, `native chunks`, and Paper
   `snapshot scan` lines. Compare cold first-spawn, successful transfers,
   queue saturation, and section skip counts. Also check for missing blocks,
   caves, biome variations, lighting and block-entity state.
5. If block data/tiles/terrain differ, set
   `chunkSnapshotCache.skipEmptySections: false` on the Paper nodes and
   repeat once; report the result before considering a merge.

This is an incremental change on draft PR #6. **Compilation is not proof of
a runtime performance gain or of block-by-block equivalence**. Full hosted
verification is still required.

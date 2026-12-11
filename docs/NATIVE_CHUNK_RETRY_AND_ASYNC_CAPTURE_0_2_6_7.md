# 0.2.6.7 — native snapshot off-main-thread assembly + get-chunk retries

**Scope:** draft PR #6; matched Gateway/Paper deployment is required. This is a
new optimization with rollback; do not merge until Paper runtime verification.

## Evidence from 0.2.6.6

- Single cold first-spawn: **5,198 ms**, versus 8,489 ms in 0.2.6.4.
- 289/289 requested chunks completed; no pending-limit failures or other errors.
- Paper East: 256-snapshot average sync block scan **14.91 ms**, native
  worker queue **460.19 ms**, encode queue **0.21 ms**, encoding **32.55 ms**.
- Paper East `Can't keep up`: 4,984 ms / 99 ticks behind. We should
  reduce the main-thread block scan before adding concurrency.

## Paper: capture on tick, scan immutable data on encoding workers

Bukkit/Paper's `org.bukkit.ChunkSnapshot` API is explicitly documented as
a **static thread-safe read-only snapshot** suitable for processing on
another thread. See
https://jd.papermc.io/paper/1.21.7/org/bukkit/ChunkSnapshot.html
and
https://jd.papermc.io/paper/1.21.7/org/bukkit/Chunk.html .

The **new native TCP path** splits snapshot work:

1. **Paper sync runner:** validate chunk ownership, use existing on-demand
   chunk load and simulation ticket, obtain `Chunk#getChunkSnapshot`,
   extract the supported live sign/container block-entity records via
   `Chunk#getTileEntities(false)`, and sample the full biome height.
   World, Chunk and Block objects **never escape** this stage.
2. **Bounded existing native encoding workers:** enumerate non-air blocks
   from the immutable palette, serialize full block-data strings, then
   encode the unchanged ServerMesh chunk binary frame.
3. **Paper cache:** the completed detached DTO can be reused, with
   dirty/clear epoch checks preventing a capture assembled after cache
   invalidation from being cached again.

This does **not** asynchronously access Bukkit `World`, `Chunk`,
`Block`, `BlockState`, plugin state mutation or simulation logic.
HTTP request handlers and prewarm snapshot builds retain the previous
synchronous implementation. The existing **2 capture / 4 encode /
32 in-flight** pipeline and native protocol version 1 are unchanged.

### Opt-out / rollback on Paper

```yaml
chunkNativeAsyncAssemblyEnabled: true
```

Set to `false` on Paper East and West, then restart, to restore the exact
0.2.6.6 section-aware sync capture behavior *without changing*
`chunkSnapshotCache.skipEmptySections` or rolling back the Gateway.

Metrics after 128/256 snapshots on Paper now include:

```text
chunkstage layer=paper-native-prepare ... avgAcquireMs=... avgSectionCopyMs=... avgTileEntitiesMs=... avgBiomesMs=... avgTotalMs=...
chunkstage layer=paper-native-assemble ... avgBlockScanMs=... avgTotalMs=...
chunkstage layer=paper-native ... avgSyncCaptureWallMs=... avgAssembleMs=... avgEncodeMs=...
```

The pre-existing `paper-capture` and `snapshot scan` lines now
primarily describe HTTP/prewarm/legacy sync captures. Do **not** compare
them as if they still covered the native async path.

The live BlockEntity DTOs are collected on Paper's server thread before
the immutable block scan; this is intentionally limited to the material
types already recognized by `PaperBlockEntityService` (supported
containers and signs), preserving live inventory/revision handling.
Runtime verification is still necessary to establish data equivalence.

## Gateway: retry before caching invalid terrain

The pinned Minestom instance implementation catches generator exceptions
and can cache an empty generated chunk. Throwing from the generator
therefore does not prevent missing terrain appearing.

A new `ChunkFetchRetry` helper makes at most **3 attempts total**
(original + 2 retries; delays **100 ms** and **250 ms**):

- Only retries known transient native capacity/wait/timeout/disconnect
  conditions; validation, identity, authentication and shard-ownership
  mismatches fail closed immediately.
- Stops retrying when the shard is no longer ONLINE.
- Runs from the existing Minestom chunk generation load task, **never the
  main tick thread**. The gateway's 32 native outstanding requests per
  shard, Paper's independent 32-bound, and native request timeout remain.
- A successful retry produces a real authoritative chunk **before
  Minestom caches it** and logs a short `chunk fetch recovered after retry`
  line. Normal first-attempt success adds no extra delay.
- If every attempt still fails, the gateway logs the error and invokes
  0.2.6.6's bounded authoritative repair. It leaves the chunk empty
  temporarily rather than presenting fabricated red diagnostic terrain.

**Important limitation:** when an entire shard remains unavailable, the
gateway cannot guarantee complete valid terrain. Finite retries and
authoritative repair reduce temporary missing chunks, but cannot turn
permanent loss of authoritative data into a correct world. No fake data
is ever treated as a successful chunk load.

## Targeted acceptance check

Use the matched 0.2.6.7 CI artifacts (Gateway + both Paper adapters).
Keep `chunkPipelineTimingsEnabled: true` on Paper and
`chunkStreamDiagnosticsEnabled: true` on Gateway.

One login near your existing East spawn is enough for the first pass.
Check the gateway's `login-stage`, `chunkdiag summary`, the new
`paper-native-prepare`, `paper-native-assemble` metrics, and
Paper's `Can't keep up` warning. Verify **289/289 chunks**, no
capacity/error terrain, no missing blocks or abnormal chunks, and
working signs/containers.

If needed, disable only `chunkNativeAsyncAssemblyEnabled` to compare
against the previous sync capture path. A controlled transient
failure-injection test remains necessary to prove the post-exhaustion
authoritative repair under failure; ordinary successful login does not
exercise it.

We prefer correctness and **zero failed chunk requests** over shaving
a fraction of a second off first spawn.

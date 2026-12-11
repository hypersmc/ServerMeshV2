# ServerMesh 0.2.6.4 — measured cold-spawn chunk pipeline (draft PR #6)

0.2.6.3 produced a **8,562 ms configuration-to-first-spawn** run with zero
reported native capacity failures. Paper East scanned an average of 35,920
positions/chunk after skipping 243 of the 384 world Y layers, but uncached
snapshot capture still averaged ~14.51 ms (256 samples). The original
implementation did **not** measure other stages separately.

This change adds *measurement only*: no new chunk protocol, world rendering
semantics, view-distance change, concurrency increase or retry policy.

## Enable for one short hosted run

Gateway `gateway.json`:
```json
"chunkStreamDiagnosticsEnabled": true
```

Paper East and West `plugins/ServerMeshPaperAdapter/config.yml`:
```yaml
chunkPipelineTimingsEnabled: true
```

Both switches default to false, and **restart the respective services** after
changing them. ServerMesh builds must be from the same 0.2.6.4 CI artifact.
Disable them after collecting the logs to eliminate extra timing overhead.

Each `chunkstage` line emits **once per 128 successfully completed chunks
in its layer**. All values are **cumulative per-stage averages in milliseconds**,
not per-player completion times. Failure paths are excluded and still use
existing error/diagnostic counters.

### Paper node — synchronous uncached snapshot capture

```text
chunkstage layer=paper-capture shard=overworld-main-east count=128 avgAcquireMs=... avgSectionCopyMs=... avgBlockScanMs=... avgBiomesMs=... avgTotalMs=...
```

- **Acquire:** get Paper World, possibly `world.loadChunk`, `getChunkAt`,
  and existing simulation ticket touch.
- **SectionCopy:** create Bukkit `ChunkSnapshot` and inspect which sections
  are empty (or near-zero work in legacy full-height mode).
- **BlockScan:** read palette/block data and block entities in kept sections.
- **Biomes:** existing complete vertical biome sampling.
- **Total:** whole uncached snapshot capture. Cached snapshots never enter
  this codepath, and no wire serialization is included.

The preexisting `snapshot scan ... avgCaptureMs` message is retained for
comparison; its timer starts **after world acquisition**, so do not treat it
as equivalent to the new `avgTotalMs` value.

### Paper node — TCP worker lifecycle

```text
chunkstage layer=paper-native shard=overworld-main-east count=128 avgWorkerQueueMs=... avgSyncCaptureWallMs=... avgEncodeMs=... avgWriteAndFlushMs=... avgTotalMs=...
```

- **WorkerQueue:** native request frame received until a worker begins it.
- **SyncCaptureWall:** time waiting for the Bukkit sync task **plus**
  snapshot lookup/capture (and cache hits if any). Compare to Paper
  `paper-capture` to estimate scheduling overhead, but samples differ.
- **Encode:** existing binary format construction/compression.
- **WriteAndFlush:** includes waiting for the shared socket write lock,
  then writing/flushing the native response. It is **not** one-way network
  latency and may include OS socket blocking.
- **Total:** worker queue + sync capture + encode + write/flush.

### Gateway — native transport

```text
[gateway] chunkstage layer=gateway-native shard=overworld-main-east count=128 avgSlotWaitMs=... avgReplyWallMs=... avgDecodeMs=... avgTotalMs=...
```

- **SlotWait:** waiting for one of the existing 32 per-shard in-flight slots.
- **ReplyWall:** request writing and waiting for its Paper response frame.
  It includes **Paper processing and network transit**, not pure TCP latency.
- **Decode:** binary snapshot decoding/validation on the gateway.
- **Total:** entire native chunk request through decode.

### Gateway — Minestom generation/application

```text
[gateway] chunkstage layer=gateway-generation shard=overworld-main-east count=128 avgFetchWallMs=... avgBlockEntityStoreMs=... avgApplyBlocksBiomesMs=... avgTotalMs=...
```

- **FetchWall:** complete node client fetch, including native transport and
  decode (or alternate client fallback if configured).
- **BlockEntityStore:** gateway's snapshot entity cache/update.
- **ApplyBlocksBiomes:** applying full block/biome data into a Minestom
  `GenerationUnit`. This does **not** measure later light propagation,
  client chunk packet encoding or rendering.
- **Total:** successful generator snapshot fetch and application.

## Reading the result

Do not sum per-layer averages to calculate the 8-second login: layers overlap,
multiple chunks run concurrently, and some data are generated or prewarmed
after spawn. Instead, find the largest per-chunk stage, check queue buildup,
and compare with the gateway's independent `login-stage` timestamps.

The normal one-shot test remains sufficient: start the three services,
login **once** to the same saved location, and send Gateway and Paper East
`chunkstage`, `snapshot scan`, `chunkdiag summary`, and `login-stage`
lines. No lengthy repeated movement tests required.

This instrumentation does not isolate network-only transit time: doing so
accurately requires carefully designed protocol timestamps or synchronized
cross-host tracing. It also does not directly time light rebuild work.
Those are possible follow-ups if timings show the unexplained delay there.

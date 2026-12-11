# ServerMesh 0.2.6.6 — reliable chunk backpressure and authoritative recovery

**Draft PR #6, incremental correctness/performance pass.**

## Evidence from 0.2.6.5

- Cold first-spawn improved from 8,489 ms (0.2.6.4) to **5,494 ms** (0.2.6.5) in one same-position hosted run.
- Gateway native 32-slot wait dropped from ~3,100 ms to ~2,342 ms; Paper native worker queue from ~801 ms to ~494 ms.
- The Paper pipeline was full at `inFlight=32`, with 27 queued for capture, 0 waiting for encode.
- One real request failed with `native chunk pipeline capacity exhausted` for East chunk `9,-15`.
- Paper reported a **106-tick / 5,319-ms** server-thread-lag warning. This is not evidence that the TCP bytes themselves are slow.

These are single-run measurements, not performance promises.

## 1. Close the gateway/Paper permit release race

Previously, Paper rejected an incoming native request immediately when its 32
end-to-end permits were busy, even if a completed response had just been
flushed and its permit would be released moments later. Gateway can consume
that response and release *its* independent slot before Paper finishes the
corresponding worker's bookkeeping.

The Paper-native input reader now waits **up to 1,500 ms** for an available
permit, using a fair semaphore. Capture and encode executors continue on their
own threads while the reader waits. The maximum accepted work remains
**32 requests per authenticated Paper socket**, covering both queues and
retained captured snapshots. This is bounded backpressure rather than an
unlimited request queue. Once the wait expires, it explicitly returns a
protocol error; new retry logic prevents that error from becoming fake
persistent terrain.

The gateway's native 32-slot limit, response ID matching, byte protocol,
authentication and node backend tickets are **unchanged**.

## 2. Remove fake error terrain and automatically repair

In 0.2.6.5, an unexpected snapshot exception caused Gateway's
`MeshChunkGenerator` to generate stone, dirt and red-concrete diagnostic
terrain, which Minestom could cache and send to a player.

The pinned Minestom `2025.07.14-1.21.7` `InstanceContainer` implementation
**catches generator errors and still caches a generated chunk**. Simply
throwing was therefore *not* a safe retry mechanism.

0.2.6.6 leaves a failed chunk **empty**, emits a visible error and enqueues
an independent **authoritative repair**:

- Deduplicated by shard/chunk; at most 512 repairs waiting.
- First retry after 400 ms, exponential backoff capped at 5 seconds.
- Re-fetch snapshot from owning Paper only while shard is ONLINE and still
  owns the chunk. Recovery after a shard outage is still handled by the
  pre-existing shard recovery refresh.
- Commit an authoritative replacement **on the Minestom instance tick**
  through the existing chunk rewrite and full-packet resend path.
- Confirm completion after the rewrite; if fetch/application fails, retry
  without fabricating a world, with bounded repetitive logging.
- Separate two-thread repair executor so failed chunks do not block the
  shard health-check scheduler.

This ensures a transient capacity error does not silently become permanent
diagnostic terrain. An empty chunk is still undesirable and may temporarily
lack collision, so **zero failures remains an explicit acceptance criterion**.
Persistent backend errors may still cause missing chunks while retries run;
this is fail-visible behavior, not successful world streaming.

## 3. Conservative capture optimization on Paper

In section-aware mode, the scanner now reads the full block state from the
already-captured immutable Bukkit ChunkSnapshot for **ordinary non-air
terrain**, instead of calling live `Chunk#getBlock` and
`Block#getBlockData` for every stone/dirt/ore/other normal block.

The existing `PaperBlockEntityService` supplies the same predicate already
used in its `blockEntitySnapshot` method: signs and supported inventory
containers are still read through live Bukkit Block/BlockState and revisions
on the synchronous Paper thread. All biome sampling remains unchanged.
The full live legacy path is retained if
`chunkSnapshotCache.skipEmptySections: false`.

The change is designed to preserve block-state/coordinate/entity data;
**visual parity and runtime performance must be verified on Paper**. We have
not moved Bukkit world access off the server main thread, increased
unbounded concurrency, altered section indexes, or changed wire contents.

## Test and deployment

- CI regression tests cover permit release race, bounded wait timeout,
  independent capture/encode, hard limit, error recovery and shutdown.
- Use the matched **0.2.6.6** gateway and Paper JARs from successful CI;
  PR remains draft and unmerged.
- Keep `chunkStreamDiagnosticsEnabled: true` on Gateway and
  `chunkPipelineTimingsEnabled: true` on both Paper adapters for one
  short cold login at the same saved location. No movement course required.
- Send `login-stage`, `chunkstage`, `chunkpipeline`, and
  `chunkdiag summary` logs from Gateway and Paper East.
- Also inspect terrain/caves, signs and containers, chunk 9,-15,
  and Paper's `Can't keep up` warnings.
- Look for **zero failed snapshot requests** and no `deferred authoritative
  chunk repair` messages. If any failure occurs, the log should show a
  `repaired transient chunk` message after the replacement is applied.
- Compare with the 0.2.6.5 baseline: 5,494 ms cold first spawn,
  2,342 ms gateway slot wait, 494 ms Paper capture queue wait,
  15.84 ms Paper block-scan time, and 106-tick lag warning.

Do not conclude success from a faster login alone: no missing chunks,
correct block entities, and Paper-tick health matter more. For rollback,
restore the matched 0.2.6.5 JARs while servers are stopped, or use the
legacy snapshot scan setting for narrowing down visual differences.

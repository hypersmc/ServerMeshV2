# ServerMesh 0.2.6.5 — bounded Paper native chunk capture/encode pipeline

**Status:** engineering increment on draft PR #6; hosted performance and
world-equivalence validation still required.

## Why this change

A controlled 0.2.6.4 cold login required **8,489 ms** from configuration
entered to first spawn, despite zero chunk errors and a correct 8-chunk
Minestom view radius. The diagnostic capture showed cumulative averages
after 256 native requests:

| Measured stage | Average |
| --- | ---: |
| Gateway native 32-slot wait | 3,099.65 ms |
| Gateway request+Paper response wall time | 858.06 ms |
| Paper native worker queue | 800.60 ms |
| Paper sync snapshot request wall time | 29.87 ms |
| Paper binary encoding | 26.38 ms |
| Gateway binary decoding | 14.89 ms |
| Gateway Minestom block+biome application | 12.13 ms |

The old Paper socket used **two workers**, each performing *both* the
synchronous Paper snapshot request and binary encoding serially. A worker
blocked on Bukkit's main thread or occupied encoding cannot start the
next capture. This makes Paper's queue wait high, in addition to gateway
waits for its independent 32 outstanding native request slots.

These numbers are per-request averages over overlapping work; **do not add
them together to calculate player login duration**. The 8,489 ms
first-spawn event is the independent user-facing measurement.

## Implementation

The private native TCP protocol remains **version 1**, with identical
authenticated handshake, wire frames, request IDs and reply matching.

Each authenticated Paper native TCP socket now owns a bounded two-stage
pipeline:

- **Capture:** 2 fixed daemon workers, dispatching Paper's existing
  synchronous snapshot action. A capture worker may block waiting for
  Bukkit main-thread execution but does not perform binary encoding.
- **Encode/send:** 4 fixed daemon workers, performing the existing binary
  palette/compression work and writing framed replies under the existing
  per-socket output lock. Encoding may complete in a different order
  than capture; reply IDs already allow this.
- **Hard bound:** one semaphore with **32 permits** for every accepted
  request, held until its response has been written or an error handled.
  This bounds both work queues *and retained chunk snapshot objects*
  instead of allowing unlimited pending compression.
- **Session ownership:** queues are created after socket authentication
  and shut down on disconnect. Reconnected Paper sessions get fresh
  queues instead of inheriting queued requests and old socket writers.
- **Overload:** if all 32 permits are occupied, the extra request
  receives a protocol error immediately rather than entering an
  unbounded queue. The gateway's independent native 32-request limit
  is **unchanged**, so a normal single-shard connection should not exceed
  the Paper bound. No silent request drops or fallbacks are introduced.

The snapshot data format, section-aware capture, world access path,
cache/dirty invalidation and client-side lighting remain unchanged.

### Prioritization

Checked Minestom's pinned `2025.07.14-1.21.7` source. Its
`ChunkRange.chunksInRange` already enumerates the initial player
window in a **center-out spiral**, and its player chunk queue comments
describe distance ordering. We intentionally do *not* add a competing
distance-priority scheduler to the Paper socket: the native frame has
no trusted player center, and changing the wire protocol solely to
assign priority could introduce cross-player unfairness and stale
position information. We first remove the measurable queue bottleneck,
then re-evaluate if priority scheduling is needed.

## Metrics and test

Set `chunkPipelineTimingsEnabled: true` on **Paper East and West**, and
keep `chunkStreamDiagnosticsEnabled: true` on Gateway for one short run.

Existing `paper-native` timing now includes the new **EncodeQueue**
stage between sync capture and encoding:

```text
chunkstage layer=paper-native shard=overworld-main-east count=128 avgWorkerQueueMs=... avgSyncCaptureWallMs=... avgEncodeQueueMs=... avgEncodeMs=... avgWriteAndFlushMs=... avgTotalMs=...
chunkpipeline shard=overworld-main-east inFlight=... captureQueued=... encodeQueued=... captureWorkers=2 encodeWorkers=4 maxInFlight=32
```

These messages are emitted through the Paper plugin logger rather than
`System.out`, eliminating the previous Paper timing-log warning.

The gateway retains existing `gateway-native` and
`gateway-generation` timings. We expect smaller Paper
`avgWorkerQueueMs` and/or gateway `avgSlotWaitMs`, but *that is a
hypothesis, not yet a performance result*. Even if queue waits shrink,
Bukkit main-thread processing or Minestom's full-window first-spawn
barrier may remain a bottleneck.

Recommended one-pass smoke test:

1. Stop Gateway, East and West, then install the **matched 0.2.6.5
   deployable JARs** from PR #6's successful CI artifact.
2. Keep chunk radius and TCP request timeout at existing values.
   Start the servers and log in once at the same saved location.
3. Capture `login-stage`, `chunkstage`, `chunkpipeline`,
   `snapshot scan`, `chunkdiag summary` and any native chunk errors.
   Compare against the 0.2.6.4 run, including both the first-spawn time
   and the per-stage averages.
4. Check for missing terrain, abnormal chunk updates, player falling,
   inventory issues and authoritative Paper player creation.
5. Reconnect once only if necessary to check warm-cache behavior.
   No repeated long-distance movement course is needed.

The Paper worker topology is fixed at 2/4/32 for this experiment, not
exposed as user-tunable unconstrained thread counts. If the new
scheduler causes a regression, roll back to the previously tested
**matched 0.2.6.4 JARs** without changing any world or player data.

## Test coverage

Added isolated JUnit tests covering:

- A second capture progressing while the first encode is deliberately
  blocked (previous combined-worker bottleneck).
- Hard global in-flight bounds and subsequent capacity recovery.
- Capture errors, encoder errors and permit recovery.
- Closed session rejecting new requests.

CI tests and a build are prerequisites for shipping this experiment,
but still **do not** prove actual server load improvement.

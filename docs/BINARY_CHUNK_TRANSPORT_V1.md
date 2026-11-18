# Binary chunk snapshots v1 (experimental)

ServerMesh currently sends chunk snapshots as large JSON objects from Paper to the
gateway. The first **opt-in** native chunk wire format in **0.2.6.0** reduces
network payload size and JSON parsing overhead while preserving the same
`ChunkSnapshot`/block-entity contract.

## Architecture

- Paper still performs safe Bukkit chunk capture on its main thread. The
  snapshot cache and world ownership rules are unchanged.
- Paper's HTTP worker serializes the completed snapshot into **chunk-local
  block-state and biome palettes**, compact local x/z coordinates, signed y
  varints, and **DEFLATE/BEST_SPEED** compression.
- Block entities retain their full JSON representation *inside* the versioned
  binary payload. Inventory contents, GUI state, sign text, and revision
  metadata must round-trip without loss.
- The payload has a wire magic, version, compression mode, bounded counts,
  bounded decompression size, and an uncompressed-data CRC32. Corrupted or
  mismatched packets are **rejected**, not silently converted to air.
- The gateway validates the returned shard/dimension/chunk identity, then uses
  the existing Minestom chunk applier, caches, and lighting path.
- This is a **binary HTTP chunk transport**, not yet a replacement for the
  existing persistent JSON-lines control channel. Client Minecraft protocol
  and backend Paper player sessions do not change.

## Enable for a controlled test

Install the **same 0.2.6.0 build** on gateway and both Paper shards.
The adapter exposes `POST /chunkSnapshotBinary` automatically. There is no
additional Paper config. In the gateway's `gateway.json` set:

```json
"chunkSnapshotBinaryTransportEnabled": true
```

Restart the gateway. **Default is false** (legacy JSON).

An older adapter that replies exactly `404 not found` for the new endpoint
falls back to the existing `/chunkSnapshot` JSON route for that shard.
Fallback is reset on shard reconnection. A malformed response, incompatible
binary version, CRC error, timeout, or HTTP error is not silently retried
through JSON: diagnose the actual failure.

No new Pterodactyl allocation is needed: this uses the existing private
Paper control HTTP ports (currently West 25712; East must use its own
configured port). **Do not expose the unauthenticated control API publicly.**

## Compare against the current baseline

1. With the flag **off**, restart the gateway, connect to West, fly into
   *previously uncached* chunks and cross the seam. Capture gateway logs,
   Paper TPS/watchdog/spark CPU, bytes transferred and load duration.
2. Repeat the same test with the flag **on**. A gateway log is emitted every
   128 successful binary chunk transfers:
   `binary chunks=<count> compressedBytes=<total> avgBytes=<bytes> latestRequestMs=<ms>`.
3. Check the same terrain, biome colours, signs and containers, shard handoff,
   and chunk refresh after mutation, with West and East active.
4. Compare serialized byte sizes under similar chunk content and CPU time.
   Compression ratios are workload-dependent: a synthetic repetitive-chunk
   unit test is *not* an actual Paper benchmark.
5. To roll back immediately, set the flag to `false` and restart gateway.
   Existing worlds, control protocols, and configs remain compatible.

## What's next (not in v1)

The main Paper snapshot cost still comes from iterating each full-height block
position and reading Bukkit block data. Binary transfer alone does **not**
solve this. The next engineering phase should benchmark and potentially adopt
a safe chunk/section capture strategy with paletted section access, revisioned
snapshot cache, delta updates, bounded queues, coalesced in-flight requests and
separate priority lanes for gameplay versus bulk streaming.

Keep the priority invariant: Paper's main thread runs Minecraft ticks; worker
threads can encode/compress immutable captured data; the gateway owns expensive
cross-shard composition and client-side rendering.

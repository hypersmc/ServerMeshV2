# Native ServerMesh binary chunk transport v1 (experimental)

Version: **0.2.6.4**. This PR is stacked on the 0.2.5.5 work in PR #5.

This is a genuinely **non-HTTP** bulk chunk transport, not binary encoded
into an HTTP response. A Paper shard establishes **two outgoing TCP sockets**
to the gateway's **existing private port 25700**:

- **Control:** pre-existing persistent JSON-lines HELLO/STATUS/gameplay request-reply.
- **Bulk data:** new authenticated, binary-framed chunk requests/responses.

Both use the same private Pterodactyl allocation. The gateway selects a
protocol by reading the connection's first four bytes. Having two physical
sockets ensures a large chunk frame cannot block the gameplay control socket.
The gateway still speaks normal vanilla Minecraft to public players.

## Protocol and workload ownership

- Gateway requests a particular shard/dimension/chunk over its persistent
  *native data socket*; no HTTP request is issued for a chunk in native mode.
- Paper's existing `PaperNodeActionService.chunkSnapshot` performs Bukkit
  capture through the safe main-thread runner. This v1 phase does **not**
  eliminate the full-height scan.
- Two bounded Paper data workers serialize the immutable snapshot using the
  versioned `SMCH` compact format: chunk-local palettes, compact x/z positions,
  signed y varints, fast DEFLATE, bounded decode/element counts and CRC32.
  Sign/container block entities remain round-trip compatible.
- Gateway validates shard ID, dimension, chunk coordinates and binary frame
  integrity, then uses **its existing chunk cache, mutations/invalidation and
  Minestom application path**.
- A limit of 32 in-flight requests per native shard socket plus a bounded
  Paper work queue prevent unlimited request accumulation. Requests and
  replies carry 64-bit correlation IDs and are scoped to a specific socket.
- Binary data reconnects independently; closing a stale data socket cannot
  unregister its replacement. Control-channel state remains separate.

## Native TCP authentication and private networking

The native data socket uses a random server challenge and HMAC-SHA256 with a
shared secret. The gateway only admits configured shard IDs. A replayed static
password is not sent on the wire. **This is authentication, not encryption.**
Traffic must remain on a restricted trusted Docker/private network; it does
not replace future mTLS, and it does not authenticate the legacy JSON-lines
control connection or HTTP APIs. Those remain separately scheduled security
work.

Generate a long shared secret locally (example):

```bash
openssl rand -hex 32
```

Keep this actual value out of Git, logs and public screenshots.

## Opt-in hosted setup

Install both **0.2.6.4** JARs on Gateway, Paper West and Paper East from the
same CI artifact. In gateway's `gateway.json`:

```json
"chunkSnapshotBinaryTransportEnabled": true,
"nativeChunkTransportSharedSecret": "THE_SAME_RANDOM_SECRET",
"nativeChunkTransportTimeoutMillis": 8000
```

On **each** Paper adapter `plugins/ServerMeshPaperAdapter/config.yml`:

```yaml
nativeChunkTransport:
  enabled: true
  sharedSecret: "THE_SAME_RANDOM_SECRET"
```

Keep `persistentTransport.enabled: true` and your existing gateway host/port.
Keep `persistentTransportRequestReplyEnabled: true` in the gateway.
**No additional allocation is needed**; the new data socket connects to
`25700`, alongside the existing control socket.

Start the gateway and then both Paper shards (or let them reconnect). Expect
`native chunk TCP connected shard=...` for each shard. After 128 transfers,
the gateway prints aggregated native compressed bytes.

If a native shard channel is absent, unauthenticated, down, times out or
sends a corrupt frame, that chunk request **fails** rather than quietly
requesting an extra expensive Paper snapshot over HTTP.

## Rollback / compatibility

This feature is **off by default**. To restore the known JSON chunk path, set
`chunkSnapshotBinaryTransportEnabled: false` on the gateway and restart it.
You may leave the Paper native socket enabled during a gateway-only rollback,
but disabling it on Paper avoids unnecessary reconnect attempts. Native v1
requires compatible 0.2.6.4 JARs; an old Paper adapter will not establish a
native channel.

Other mesh operations still use the existing JSON-lines persistent transport
and optional HTTP fallback; removing HTTP entirely is a **subsequent project
milestone**. Do not disable the Paper control HTTP listener yet.

## Required before merging

1. Compare JSON (flag off) versus native TCP (flag on) with similarly uncached
   terrain; record **gateway CPU**, Paper TPS/spark main-thread cost, payload
   bytes, and chunk load latency.
2. Walk through negative-world coordinates, West/East handoff, and newly
   generated terrain. Confirm blocks, biome colouring, lighting, signs,
   containers, block mutations, refresh and shard offline/reconnect.
3. Verify a wrong shared secret fails closed. Try restarting West while East
   stays available and ensure it re-establishes its own data channel.
4. Verify a loaded gateway chunk does not trigger a duplicate Paper snapshot
   and that invalidation still refreshes changed blocks.
5. Check Pterodactyl console shutdown/restart on the gateway and both Paper
   shards. Leave #5 and #6 as drafts until hosted proof is recorded.

## Later architectural milestones

- Remove full-height per-block Paper scans with safe section/palette capture.
- Add authoritative chunk revisions, coalesced requests and section deltas.
- Separate priorities and load shedding for bulk chunk/initial world prewarm,
  versus latency-sensitive gameplay.
- Replace remaining HTTP control/debug fallbacks with authenticated native
  channels while preserving a deliberate migration/test mechanism.
- Stronger transport security (e.g. mutual TLS) for untrusted networks.

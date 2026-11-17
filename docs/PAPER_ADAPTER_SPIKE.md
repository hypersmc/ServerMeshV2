# Paper Adapter Spike

The gateway now has two node implementation paths:

```text
Current demo node:
  gateway -> MeshNodeClient -> HttpMeshNodeClient -> servermesh-node

Paper spike:
  gateway -> MeshNodeClient -> HttpMeshNodeClient -> Paper plugin HTTP API
```

The goal of this spike is to check whether the node API is shaped well enough for a Paper-backed shard before building more gameplay systems only against the demo node.

## First test layout

```text
west shard: servermesh-node demo, port 25610
east shard: Paper server + ServerMeshPaperAdapter, port 25611
gateway: servermesh-gateway, port 25565
```

The existing `configs/gateway.json` already points east to `http://127.0.0.1:25611`, so no gateway config change is required if the Paper adapter uses the default east config.

## What works in the spike

```text
/health
/chunkSnapshot
/prewarmChunks
/block/mutate
/entities/near
/entity/interact
/entity/import
/entity/export
/player/prepareImport
/player/promote
/player/demote
/player/shadow
/input/player
/player/damage
/player/respawn
/players/near
/debug/players
```

## Plugin compatibility truth

This spike does **not** magically make all Paper plugins work with ServerMesh.

The real client is connected to the gateway, so Paper does not have a normal `Player` object for the gateway user. Existing plugins that require real Bukkit player events, ProtocolLib packets, or NMS `ServerPlayer` connections will need more work.

For now, the adapter fires `ServerMeshBlockMutationEvent` for gateway-originated block changes. This is enough to prove Paper-side plugins can observe/cancel mesh mutations, but it is not equivalent to Bukkit's normal block events.

## Next Paper-specific milestone

Build a compatibility bridge for player-context events:

```text
Gateway player action
  -> Paper adapter receives action
  -> adapter creates/updates Paper-side shadow player context
  -> adapter can call plugin-visible compatibility events
  -> plugins can cancel/modify
  -> Paper world mutates
  -> gateway streams authoritative result
```

This is the hard part required before promising broad plugin support.


## 2026-05-03 hotfix: noisy Paper HTTP stream warnings

If Paper logs repeated `insufficient bytes written to stream` warnings, use the `paper-http-hotfix` build. The first spike used fixed-length responses from the embedded JDK HTTP server. If the gateway timed out while Paper was still preparing a chunk snapshot on the main thread, the client side closed the connection and the JDK server printed a large suppressed stack trace.

The hotfix changes the Paper adapter HTTP responses to chunked transfer and increases the gateway HTTP timeout for Paper-style nodes. This does not make HTTP the final transport; it only makes the Paper spike less noisy while we keep prototyping.

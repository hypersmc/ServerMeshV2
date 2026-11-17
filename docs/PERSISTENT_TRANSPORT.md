# ServerMesh persistent transport v1

This build adds the first persistent shard-to-gateway transport.

It does **not** remove HTTP yet. HTTP/JSON is still used for chunk snapshots, block mutations, entity/player requests, and debug endpoints. The new transport is a JSON-lines socket used for:

- shard `HELLO`
- continuous shard `STATUS`
- low-latency liveness
- pushed player/entity/debug snapshot data for future delta streaming

## Ports

Gateway listens for node transport connections on:

```text
127.0.0.1:25700
```

Configured in `configs/gateway.json`:

```json
{
  "persistentTransportEnabled": true,
  "persistentTransportHost": "0.0.0.0",
  "persistentTransportPort": 25700,
  "persistentTransportPreferredForHealth": true,
  "persistentTransportHealthFallbackToHttp": true,
  "persistentTransportHeartbeatTimeoutMillis": 3000
}
```

Demo nodes and the Paper adapter connect back to that port using:

```json
{
  "persistentTransportEnabled": true,
  "gatewayTransportHost": "127.0.0.1",
  "gatewayTransportPort": 25700,
  "persistentStatusIntervalMillis": 500
}
```

Paper config uses the same values under:

```yaml
persistentTransport:
  enabled: true
  gatewayHost: 127.0.0.1
  gatewayPort: 25700
  statusIntervalMillis: 500
```

## Expected logs

Gateway:

```text
[gateway] persistent mesh transport listening on 0.0.0.0:25700
[gateway] persistent node connected: shard=west backend=demo-node protocol=servermesh-jsonl-status-v1
[gateway] persistent node connected: shard=east backend=paper-adapter protocol=servermesh-jsonl-status-v1
```

Node/Paper:

```text
[servermesh] persistent transport connected to gateway 127.0.0.1:25700 as east
```

## Why this exists

The old `/health` polling path could false-offline a Paper shard when chunk work blocked long enough for one or more probes to timeout. This transport gives the gateway a separate lightweight status channel, so liveness is not tied to expensive chunk requests.

## Still HTTP for now

The gateway still uses HTTP for most request/reply actions in this build. The next transport milestones are:

1. request/reply envelope over the persistent channel
2. chunk/entity/player subscriptions
3. pushed deltas instead of polling snapshots
4. binary/compressed payloads for chunk sections

## Request/reply v2

This build extends the JSON-lines persistent connection beyond HELLO/STATUS.
The gateway can now send small REQUEST messages to a connected shard and wait for
that shard to answer with a REPLY on the same socket.

Runtime defaults:

```json
{
  "persistentTransportRequestReplyEnabled": true,
  "persistentTransportRequestTimeoutMillis": 1500,
  "persistentTransportRequestReplyFallbackToHttp": true,
  "persistentTransportUseForStreamingQueries": false
}
```

Operations that prefer persistent request/reply now:

- `/player/prepareImport`
- `/player/promote`
- `/player/demote`
- `/player/shadow`
- `/input/player`
- `/player/damage`
- `/player/respawn`
- `/entity/interact`
- `/entity/import`
- `/entity/export`
- legacy `/authority/promote` and `/authority/demote`

Still HTTP-first in this build:

- `/chunkSnapshot`
- `/block/mutate`
- `/prewarmChunks`
- debug endpoints

`/entities/near` and `/players/near` can be moved onto the persistent channel by
setting `persistentTransportUseForStreamingQueries=true`, but it is left off by
default while the project is still using polling instead of subscriptions/deltas.

The gateway keeps HTTP fallback enabled during migration. If a persistent request
times out, the gateway logs the failure and retries the same operation through
the existing HTTP node API. Disable fallback only when testing the transport
itself.

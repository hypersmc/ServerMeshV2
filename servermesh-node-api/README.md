# servermesh-node-api

Transport-neutral contract used by the gateway to talk to any mesh node implementation.

Current implementation:

```text
servermesh-gateway -> HttpMeshNodeClient -> servermesh-node HTTP/JSON endpoints
```

Future implementations can keep the same gateway-facing API while changing the backing node:

```text
servermesh-gateway -> NettyMeshNodeClient  -> persistent mesh protocol
servermesh-gateway -> HttpMeshNodeClient   -> Paper plugin adapter HTTP endpoint
servermesh-gateway -> LocalTestNodeClient  -> in-process tests
```

The goal is that gameplay systems in the gateway depend on `MeshNodeClient`, not on Minestom,
Paper, HTTP, Netty, or any particular shard runtime.

## Persistent transport v1

`com.servermesh.nodeapi.transport.PersistentNodeStatusClient` is shared by demo nodes and the Paper adapter. It connects shard -> gateway over a JSON-lines socket and pushes `HELLO` plus periodic `MeshNodeStatus` snapshots. The gateway uses those snapshots for lightweight liveness before falling back to HTTP.

This is deliberately not the full future transport yet. Request/reply methods in `MeshNodeClient` still exist and are still backed by HTTP in this build.

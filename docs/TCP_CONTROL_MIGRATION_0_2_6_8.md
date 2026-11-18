# ServerMesh 0.2.6.8 — TCP-first prewarming and block mutations

Draft PR #6 extends the existing **persistent JSON-lines control TCP** connection.
Native binary chunk snapshots still travel over the independent data TCP socket,
not through HTTP or the JSON-lines control connection.

## Migration scope

- Prewarm: `/prewarmChunks` may use persistent TCP; a **bounded single prewarm worker**
  at the node keeps chunk-loading work off the connection's read and heartbeat loop.
- Block mutations: `/block/mutate` may use persistent TCP. Responses retain the full
  authoritative chunk snapshot, so the gateway keeps the existing cache semantics.
  Because responses may be large, this is an opt-in experiment; a future version
  should move mutation snapshot payloads to binary data frames.
- Demo and Paper nodes accept both operations; the HTTP API is unchanged.
- No new private listener port or Pterodactyl allocation.

## Configuration on Gateway

```json
{
  "persistentTransportEnabled": true,
  "persistentTransportRequestReplyEnabled": true,
  "persistentTransportUseForPrewarm": true,
  "persistentTransportUseForBlockMutations": true,
  "persistentTransportBlockMutationTimeoutMillis": 8000
}
```

Both new `UseFor` flags default to `false`. Enable prewarm first. Enable
mutations for a supervised test of placement, break drops, interactive blocks,
and shard-border behavior. Restart Gateway after editing its config.

No Paper config change is required beyond an enabled persistent transport.

## Failure model

- Before a persistent session is available, Gateway uses HTTP as before.
- After sending a TCP block mutation, a timeout/disconnect is **ambiguous**:
  Paper may have applied it. Gateway **does not** replay it over HTTP.
  The gameplay action fails visibly and can be reconciled with authoritative
  world state; future work should add a durable per-shard transaction ledger.
- Prewarm is safe to request again operationally, but this migration avoids
  automatic HTTP replay of a timed-out TCP prewarm to limit duplicate chunk work.
- Existing control operations retain their prior configurable HTTP fallback.
- The existing `HttpMeshNodeClient` chunk cache and latest-mutation-sequence
  guard are reused by HTTP and TCP responses.

## Tests and rollback

1. Run Maven CI and verify Gateway/Paper adapter versions match.
2. With prewarm TCP enabled, log in and observe Paper chunks appearing normally.
3. Enable mutation TCP and check placed blocks, break drops, doors/levers,
   signs/containers, and cross-shard boundary authority.
4. Test briefly disconnecting the control session: no second mutation may
   execute merely because an acknowledgement was lost.
5. Revert either `UseFor` flag to `false` for its original HTTP route.
   The native binary chunk TCP switch remains independent.

A full snapshot riding on control JSONL can delay other small control messages;
this is why the mutation switch is **off by default**. Moving large mutation
snapshots to the binary data channel is a separate migration step.

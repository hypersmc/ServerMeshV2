# Paper adapter health hotfix

This build fixes a false-offline issue seen when a Paper-backed shard is busy loading/generating chunks or processing a mesh block action.

Changes:

- The Paper adapter `/health` endpoint no longer calls into the Bukkit main thread.
- The embedded Paper adapter HTTP server now uses a worker pool instead of the JDK default executor, so `/health` is not stuck behind chunk snapshot requests.
- The gateway now requires multiple consecutive failed health probes before marking an already-online shard offline.
- Health timeout defaults were relaxed for Paper-backed shards.
- Broken-pipe noise from abandoned `/health` responses is suppressed.

New gateway config knobs:

```json
"shardHealthTimeoutMillis": 1500,
"shardHealthFailureThreshold": 3,
"shardInitialOnlineSuccessThreshold": 1
```

If a Paper server is extremely slow while first generating terrain, increase `shardHealthTimeoutMillis` to `2500` or `3000` before treating it as a real mesh failure.

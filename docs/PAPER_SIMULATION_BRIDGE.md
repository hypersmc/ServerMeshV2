# Paper simulation bridge notes

This build adds the first bridge between a gateway-only player and Paper-side vanilla simulation.

## Fixed: block material fallback

Gateway-originated block placement now sends the held item material key to the node, and the Paper adapter rejects unknown material keys instead of silently falling back to stone. This prevents placements such as sand/gravel/wool/logs from becoming stone when the adapter cannot parse the key.

## Paper simulation chunk tickets

When the only real player is connected to the ServerMesh gateway, Paper may not have any normal server-side players near the shard area. Without loaded/ticking Paper chunks, vanilla behavior such as falling sand, entity movement, and physics can appear to work only when a normal client is directly connected to Paper.

The adapter now keeps gateway-observed chunks alive with Paper plugin chunk tickets. Tickets are refreshed by:

- chunk snapshot requests
- prewarm requests
- entity interest queries
- player input/authority/shadow updates
- block mutations

Config:

```yaml
simulationChunkTickets:
  enabled: true
  radiusChunks: 2
  ttlMillis: 15000
  cleanupIntervalMillis: 2000
  forceLoaded: false
```

`forceLoaded` is false by default because force-loaded chunks are heavier and can interfere with administrator expectations. Enable only for debugging if plugin tickets are not enough for your Paper configuration.

## Physics resync

For physics blocks like sand/gravel, the adapter now resamples the affected column shortly after a mesh block mutation and pushes block deltas to the gateway. This is a temporary bridge until Paper entity delta streaming is implemented.

Expected sand behavior in this build:

1. The placed sand should remain sand, not become stone.
2. Paper should have a chance to tick the chunk without a directly connected Paper client.
3. The source block and final landed block should update through block deltas.
4. The falling entity may still be visually rough until the next Paper entity delta bridge milestone.

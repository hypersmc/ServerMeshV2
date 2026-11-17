# Portal projection node isolation and cached update fix

This pass keeps the working fake-player renderer and movement path unchanged while separating slow Paper/node polling from the 50 ms gateway-live player projection loop.

## Changes

- Gateway-live projected players are now the only projections traversed by the fast 50 ms loop.
- Node-backed mobs and optional node-player fallbacks are updated only when a node query completes.
- Slow node calls run on an isolated fixed worker pool instead of inside the node scheduling thread.
- Only one node query may be in flight per portal viewer. A slow request cannot build a backlog of repeated requests.
- Node results are copied into immutable per-viewer cache entries before they are published.
- Node-backed and gateway-live projections have separate missing/despawn passes, so one loop cannot accidentally remove or repeatedly update the other loop's proxies.
- `/players/near` fallback polling is disabled by default because gateway-connected players are already authoritative for the current single-gateway architecture.
- The default mob/node poll interval is increased from 300 ms to 500 ms.

## New configuration

```json
"portalThroughEntityProjectionNodePollIntervalMillis": 500,
"portalThroughEntityProjectionNodeQueryWorkers": 2,
"portalThroughPlayerProjectionNodeFallbackEnabled": false
```

Enable `portalThroughPlayerProjectionNodeFallbackEnabled` only when players may exist on a target Paper/node without being connected to this gateway.

## Debug output

Projection debug now separates cheap dispatcher time from actual node request time:

- `liveAvg`: gateway-live projection loop duration.
- `nodeDispatchAvg`: time spent dispatching isolated node work.
- `nodeQueryAvg`: actual node request and transform time.
- `nodeInFlight`: current isolated node queries.
- `nodeBusySkips`: refreshes skipped because the previous query for that viewer is still running.

The key runtime expectation is that a high `nodeQueryAvg` no longer delays the 50 ms gateway-live player projection loop.

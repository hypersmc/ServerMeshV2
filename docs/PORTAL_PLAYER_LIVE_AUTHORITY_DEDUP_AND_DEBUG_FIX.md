# Portal player live-authority deduplication and debug cleanup

## Problem

When two players viewed each other through opposite sides of a portal, the gateway processed the same projected player from both sources:

- `gateway-live`
- Paper `/players/near` node snapshots

The normal projection debug option also printed one line for every candidate on the fast projection loop. With two active viewers this could flood stdout and add avoidable latency.

## Changes

- Treat a gateway-connected player in the target dimension as authoritative for through-portal player projection.
- Skip Paper player snapshots for UUIDs currently known live by the gateway.
- Remove cached node-player entries before merging them into the fast live projection view when the same UUID is live.
- Keep `/players/near` as a fallback for players that are not connected to this gateway.
- Keep the existing fake-player movement/rendering path unchanged.
- Change `portalThroughEntityProjectionDebug` to rate-limited performance summaries and important errors.
- Add `portalThroughEntityProjectionVerboseDebug` for intentionally noisy per-candidate/spawn/despawn output.

## Debug settings

Normal diagnostics:

```json
"portalThroughEntityProjectionDebug": true,
"portalThroughEntityProjectionVerboseDebug": false
```

This prints one rate-limited summary instead of one line per candidate. The summary includes live player candidates, node fallbacks, and node snapshots skipped because gateway-live state was authoritative.

Only enable verbose debug for short targeted tests:

```json
"portalThroughEntityProjectionVerboseDebug": true
```

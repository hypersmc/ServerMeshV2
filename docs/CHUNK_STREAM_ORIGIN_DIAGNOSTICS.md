# Native chunk source/saturation investigation (PR #6, 0.2.6.2)

This is a **diagnostic-only pass**, not a transport redesign. The native
transport still permits 32 in-flight requests per shard with the same configured
timeout; on failure the generator still applies its existing diagnostic terrain
fallback. The only non-diagnostic behavior change is suppressing repeated copies
of the *same capacity warning* for five seconds per shard.

## Why

After a login and a Paper teleport to block `400.30, -55.06` (chunk
`25,-4`), the gateway logged thousands of chunk requests spanning roughly
`x=-7..57`, `z=-36..28`: **a square of radius 32 chunks centered on the
teleport destination**, not a trail between the old position and target.

That pattern may come from Minestom's internal client view-distance/teleport
loading, explicit ServerMesh interest windows, or more than one cause. The
previous HTTP backend was **not tested under equivalent conditions**. A native
concurrency limit makes the pressure visible but doesn't prove where the
excessive requests originated.

## Turn on for one hosted capture

In the gateway's `gateway.json`:
```json
"chunkStreamDiagnosticsEnabled": true
```

Restart only after saving config; use the new 0.2.6.2 gateway JAR. No Paper
configuration change is needed. Disable again after collecting the snapshot.

Look for these gateway lines:
```text
[gateway] chunkdiag enabled minestomServerViewRadius=... streamRadius=... prewarmRadius=...
[gateway] chunkdiag position player=... event=configuration-target ... targetChunk=... effectiveViewRadius=...
[gateway] chunkdiag position player=... event=first-spawn-selected ... targetChunk=...
[gateway] chunkdiag position player=... event=paper-teleport-request:initial-paper-spawn ... jumpChunks=...
[gateway] chunkdiag position player=... event=explicit-window:initial-spawn ...
[gateway] chunkdiag position player=... event=explicit-window:accepted-movement ...
[gateway] chunkdiag prewarm player=... shard=... centerChunk=... radius=... via=node-prewarm ...
[gateway] chunkdiag summary shard=... intervalMs=... requested=... completed=... pendingLimit=... otherFailed=... nearTrackedWindow=... outsideTrackedWindow=... noRecentPlayer=... maxDistanceChunks=... outsideSample=...
[gateway] native chunk capacity saturated shard=... dimension=... sample=... (other failures suppressed for 5s; see chunkdiag summary if enabled)
```

`clientViewRadius` is the last client setting known when the event fired;
`effectiveViewRadius` is the minimum of the client setting and Minestom's
`ServerFlag.CHUNK_VIEW_DISTANCE`. `minestomServerViewRadius` is the actual
runtime value (can differ from config's `streamRadiusChunks`).

`nearTrackedWindow` and `outsideTrackedWindow` are **nearest-player
proximity counts** for requests that reached the generator, not definitive
call-stack attribution: Minestom can invoke the generator internally without
a player/source parameter. `outsideSample` gives the farthest observed
request and its nearest recently tracked player, location and last event;
`maxDistanceChunks` is the square/Chebyshev radius of that sample. If the
source is a teleport or a player view-distance loop, requests should cluster
within that radius of the destination, rather than trace a line of intermediate
centers. `noRecentPlayer` counts chunks without a tracked player from the
same dimension in the last 30 seconds. These counters are approximate when
multiple players are nearby or events race with generation.

`prewarm` lines are outbound shard prewarm operations (existing async node
operations), NOT one native snapshot transfer each. They are logged so a
prewarming radius or request pattern cannot be confused with Minestom's
automatic player chunk loading.

The logging is bounded: one per distinct explicit window/position event,
the per-shard counters every ~5 seconds while active, and at most one native
capacity warning per shard every 5 seconds. Detailed per-chunk failure spam
for capacity saturation is suppressed, **but failures still occur and the
fallback behavior has not yet changed**.

## One-pass test

Use the same world and player saved position. Login once with the debug flag
enabled, wait for chunks to settle, then move or perform the same teleport that
previously produced the flood. Capture the gateway's `chunkdiag` lines and
any capacity warning, along with player/teleport lines. If logged radius is 32
while ServerMesh's explicit stream radius is 8, investigate Minestom effective
view radius and unexpected preloads before raising the native concurrency cap.

After collecting evidence, disable `chunkStreamDiagnosticsEnabled` and
restart. Do not change `streamRadiusChunks`, view distance or the 32 native
pending-request limit during this controlled run.

## Known limitations

- This instrumentation provides *correlated request origins*, not complete
  per-request causal tracing through Minestom's asynchronous generator.
- Prewarm requests can be sent to more than one configured shard even when
  only one owns the player's position; that alone doesn't imply a handoff.
- Actual TCP request occupancy, Paper snapshot times and transport queue wait
  percentiles are not yet separately timed.
- A large square of failures does not prove that all those chunks were loaded
  at once; counters are accumulated over the report interval.

# Through-portal player projection performance pass

This pass keeps the working fake-player rendering and `Entity#teleport(...)` movement path, but removes avoidable contention when players look through portals from both sides.

## Changes

- Split projection work into two loops:
  - gateway-connected player movement: 50 ms
  - Paper/node entity and fallback player snapshots: 300 ms
- Node requests now update a cache and no longer block the live player projection loop.
- Record accepted `PlayerMoveEvent` poses once and reuse them for all portal viewers.
- Coalesce overlapping fake-player teleports so only the newest pending pose is retained.
- Avoid repeated attach attempts while an attach is already in progress.
- Skip movement packets below configurable position/rotation thresholds.
- Avoid reapplying unchanged entity metadata and names on every live tick.
- Cache the reflective `sendPacket` method lookup.
- Add optional timing output under `portalThroughEntityProjectionDebug`.

## Config

```json
"portalThroughPlayerProjectionLiveIntervalMillis": 50,
"portalThroughEntityProjectionNodePollIntervalMillis": 300,
"portalThroughPlayerProjectionPositionEpsilonBlocks": 0.005,
"portalThroughPlayerProjectionRotationEpsilonDegrees": 0.35,
"portalThroughEntityProjectionPerformanceLogIntervalMillis": 5000
```

Set `portalThroughEntityProjectionDebug` to `true` temporarily to print lines like:

```text
[gateway] portal projection perf viewers=2 visible=4 proxies=4 liveAvg=0.42ms nodeAvg=8.31ms poseUpdates=96 poseSkips=102
```

## Manual test

1. Put one player on each side of the portal.
2. Have both players keep the portal preview active.
3. Move, turn, crouch, and punch on both sides.
4. Confirm projected movement is smoother and crouch/look/swing still work.
5. Confirm fake players still unload and reappear correctly.
6. Optionally enable projection debug and capture the performance line if movement is still visibly delayed.

# Dimension-wide time and weather (0.2.6.28)

The .27 environment relay followed each controlling backend player. This made a same-dimension handoff visibly switch between independent clocks/weather. The new path uses one fixed source shard per dimension and distributes its environment over authenticated persistent TCP, independently of player movement or backend sessions.

## Configuration

Enabled by default. By default the first configured route in each dimension is the source. Recommended explicit configuration for the standard west/east test mesh (merge into the existing world section):

```json
"world": {
  "worldEnvironmentSyncEnabled": true,
  "worldEnvironmentLeaders": {
    "minecraft:overworld": "overworld-main-west"
  }
}
```

Other dimensions default to their first configured route. An invalid configured source for a dimension fails startup. Set worldEnvironmentSyncEnabled=false to restore .27's per-backend relay. Matching Gateway and Paper adapter versions required. No extra port or HTTP endpoint.

## Behavior

- Roughly once per second, Gateway reads the source's full daylight time, daylight/weather cycle gamerules, storm/thunder state and weather duration counters on Paper's main thread.
- Each online follower in that dimension receives the sample over the ordered authenticated RPC path. Followers keep native time ticking; correct drift greater than four ticks (exact correction if daylight frozen). Apply weather flags only if different, and correct timer differences over forty ticks or zero/nonzero discrepancies. The source's daylight and weather cycle gamerules are authoritative and are copied to followers. Source is never modified.
- Gateway maintains one continuous Minestom instance environment per dimension; ignores per-backend time/weather packets when shared mode enabled. Normal same-dimension handoffs no longer reset sky state or restart weather transitions. Time corrections are thresholded; weather transitions are 100 ticks and only start when the source's target state changes. A new viewer gets current time and target weather. These are native packets, no client mod.
- Change time/weather on the designated source Paper console. A command on a follower may be overwritten at the next synchronization; global command routing and distributed bed/sleep logic are not included. Other gameplay gamerules are untouched.
- If source offline, preserve last observed frontend weather and let the last clock rate continue; stop sending follower corrections until source returns. No automatic source election or split-brain. Follower gameplay can diverge during this period. Reconnection converges on next successful poll; no guarantee of exact tick lockstep under load. Polls use bounded RPC timeouts and monotonic transit estimates. Queued actions can still execute late, and local weather evolution / plugin-cancelled time changes can cause temporary drift. World age, per-player weather overrides and exact native rain strength interpolation are not replicated; the shared frontend uses storm/thunder targets and its own smooth transitions.

## Test
1. Deploy matching .28 Gateway and all Paper adapters. Verify logs print one leader per dimension.
2. On leader console: time set day; time set night; weather rain; weather thunder; weather clear. Check both follower world state (time query daytime, gamerule doDaylightCycle, etc.) and client visual state. Cross border repeatedly during a transition.
3. Disable daylight cycle on source and verify both servers and the client stop; re-enable afterwards. Use daylight detectors and mob spawning to compare shard simulation.
4. Stop follower and bring it back; verify convergence. Stop leader; verify the sky is not reset when entering another available shard. Restart leader; verify convergence.
5. Check Nether/dimension transitions, initial joins, and the prior sign fix. A test-world weather command affects that whole dimension now.
Unit tests cover fixed source selection, bounded extrapolation, frozen time, drift thresholds. No real Minecraft client or multi-shard integration test yet.

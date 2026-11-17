# Portal route identity / entity stability fix

This patch hardens the first Paper-backed portal/dimension work against mixed shard names while migrating from the older demo route names (`west`/`east`) to real Paper adapter shard names (`overworld-main-west`, `nether-main-west`, etc.).

## Problem

After Nether/dimension routing was added, two related issues showed up during testing:

1. Player handoff could spam `/player/prepareImport` every movement tick when the gateway route id and the Paper adapter `shardId` did not match. Paper rejected the request with messages such as:

   ```text
   wrong target shard. request=east node=overworld-main-west
   ```

2. Entity streaming could blink because gateway polling used the configured route id while Paper live entity deltas used the Paper adapter shard id. The same semantic entity could appear to change authority owner, for example:

   ```text
   mesh entity west:cow-1 authority owner changed west -> overworld-main-west
   ```

## Fixes

- Failed player handoff attempts now enter the normal handoff cooldown, preventing repeated prepare/promote spam while a route or Paper config mismatch is being corrected.
- Paper player authority validation now tolerates a route-id/adapter-id mismatch only when the request snapshot is inside the Paper adapter's strict configured bounds. This keeps correctly-routed real Paper nodes usable during naming migration while still rejecting out-of-bounds or genuinely misrouted handoffs.
- Gateway entity polling canonicalizes Paper snapshots to the configured `ShardRoute` id when the route owns the entity position. This prevents HTTP polling and persistent live deltas from fighting over different owner ids for the same entity.
- Gateway persistent entity deltas now resolve unknown Paper adapter shard ids back to the strict configured route owner by dimension and position.
- Paper entity remove deltas now include the Paper adapter dimension instead of falling back to overworld.

## Operational note

The clean long-term setup is still to keep gateway route ids and Paper adapter `shardId` values identical. This patch makes mixed ids survivable during migration, but matching ids remain easier to reason about and debug.

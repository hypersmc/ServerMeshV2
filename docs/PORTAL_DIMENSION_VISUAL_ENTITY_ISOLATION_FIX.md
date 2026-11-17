# Portal dimension visual/entity isolation fix

This pass fixes the first practical Nether transfer regressions after the portal foundation:

- Nether client instance still used the overworld Minestom dimension type, so the client kept overworld sky/fog.
- Mesh entities were still attached to the gateway's default instance, so Nether entities could appear in the overworld after transfer or persistent entity deltas.
- Entity polling only considered the default instance's players, so players in non-overworld dimensions could miss normal entity stream cleanup/polling.
- Overlapping shard routes could silently pick whichever route appeared first, making test configs with a broad catch-all route harder to reason about.

## Gateway dimension instances

`GatewayDimensionInstances` now attempts to create the client-facing Nether and End instances with Minestom's real Nether/End dimension types through reflection. This avoids compile-time coupling to one exact Minestom constant name, while still using the correct built-in type when present.

Known candidate constants tried:

- Nether: `THE_NETHER`, `NETHER`
- End: `THE_END`, `END`

If the local Minestom build does not expose these constants, the gateway falls back to `DimensionType.OVERWORLD` and logs the dimension type it actually used.

## Entity streaming

`EntityStreamManager` now receives `GatewayDimensionInstances` and attaches/polls/loads entities by snapshot dimension instead of always using the default gateway instance.

Important changes:

- entity polling iterates players in every configured dimension instance
- persistent entity deltas materialize entities in the snapshot dimension instance
- entity chunk loads use the snapshot dimension
- item pickup checks only players in the same dimension
- entity interaction requests now include the entity/player dimension instead of defaulting to overworld
- tracked entity keys are dimension-qualified to avoid overworld/nether ID collisions

This should prevent Nether mobs/items from becoming visible to overworld players.

## Route overlap handling

`RegionDirectory` now warns when two routes overlap in the same dimension and uses the most-specific/smallest bounds when more than one route contains a position.

Your test config has an intentional overlap:

```json
west: minX=-30000000 maxX=-1
oveworld-main-east: minX=-30000000 maxX=30000000
```

That means negative overworld x positions are contained by both routes. The new behavior should choose the narrower west route for those negative coordinates and warn in the gateway console instead of silently depending on list order.


## Follow-up client dimension key fix

See `PORTAL_CLIENT_DIMENSION_KEY_FIX.md`. The first visual/entity isolation pass still relied on guessed `DimensionType` constants. The follow-up patch now constructs vanilla dimension-type registry keys directly when those constants are absent.

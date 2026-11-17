# Paper Entity Delta Bridge

This build adds the first live Paper entity simulation bridge.

Previously the gateway mostly learned about Paper entities through `/entities/near` polling. That made fast Paper-side simulation, especially falling blocks, feel delayed because the gateway only saw snapshots at polling intervals.

Now the Paper adapter can push entity deltas over the persistent transport:

```text
Paper entity spawn/move/remove
  -> Paper adapter scans loaded/ticking owned entities
  -> adapter pushes /entity/delta
  -> gateway upserts/removes the client-visible mesh entity immediately
```

## New persistent push

```text
/entity/delta
```

Payload type:

```java
com.servermesh.common.entity.EntityDelta
```

Actions:

```text
UPSERT  create or update the visible mesh entity
REMOVE  despawn the visible mesh entity
```

Falling blocks now carry their `blockState`, so a falling sand entity should render as sand instead of Minestom's default falling-block material.

## Gateway config

```json
"paperEntityDeltaBridgeEnabled": true,
"paperEntityDeltaBridgeDebug": false
```

## Paper config

```yaml
liveEntityDeltas:
  enabled: true
  debug: false
  intervalTicks: 2
  periodicRefreshTicks: 20
  moveEpsilonBlocks: 0.03
  maxEntitiesPerTick: 512
```

`intervalTicks` controls how often the adapter scans loaded Paper entities and pushes changes. `2` means roughly 10 updates per second.

`periodicRefreshTicks` resends unchanged entities occasionally so the gateway does not treat stationary Paper entities as missing while the older polling path still exists.

## Current limitations

This is still JSON-lines and snapshot-style deltas, not a final binary entity protocol. It should feel much better for falling blocks/mobs/items, but it is not yet vanilla-perfect interpolation.

Direct players connected to the Paper shard are intentionally not streamed as mesh entities; player visibility is handled by the gateway's mesh player system.

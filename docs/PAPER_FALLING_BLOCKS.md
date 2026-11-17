# Paper falling block bridge

This patch fixes the first visible falling-block material bug in the Paper bridge.

## Problem

Paper exposes falling sand/gravel/anvils as `minecraft:falling_block` entities. The gateway was already streaming the entity position, so the falling motion was visible, but it did not know which block the falling entity represented. Minestom therefore spawned the client-facing falling-block entity with its default object data, which rendered as stone.

## Fix

`MeshEntitySnapshot` now has an optional `blockState` field. Normal mobs/entities leave it null. Paper `FallingBlock` snapshots fill it with the Bukkit material key, for example:

```json
{
  "type": "minecraft:falling_block",
  "blockState": "minecraft:sand"
}
```

The gateway applies this value to Minestom's `FallingBlockMeta` before spawning/updating the client-visible entity.

## Expected behavior

Placing sand on the Paper shard should now show:

1. sand block placement,
2. sand falling-block entity, not stone,
3. source block becoming air,
4. landed sand block after Paper physics finishes.

The animation is still driven by polling `/entities/near`, so it may not be perfectly smooth yet. A later entity delta transport should replace polling with pushed Paper entity movement deltas.

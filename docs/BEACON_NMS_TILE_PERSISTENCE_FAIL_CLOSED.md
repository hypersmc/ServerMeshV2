# Beacon NMS Tile Persistence Fail-Closed Fix

## Problem

The beacon UI could accept/consume a valid payment item, but `/data get block` on the Paper shard still showed no `primary_effect` or `secondary_effect` on the actual beacon block entity.

That proved the mesh was still committing payment based on a false-positive beacon selection path. Bukkit's `Beacon` block-state API could report a selected effect in the transient `BlockState` object even though the vanilla block-entity data remained empty.

## Fix

Beacon confirmation is now fail-closed around real tile persistence:

- The Paper adapter first tries to write the beacon selection directly into the live NMS beacon block entity using reflection.
- It resolves the NMS mob-effect handle from Bukkit's `PotionEffectType` and writes the live tile's primary/secondary effect fields or setter methods.
- It marks the block entity dirty and sends a block update.
- Bukkit API and `/data merge block` are now only secondary side effects, not proof of success.
- If the live tile write cannot be proven, the workstation action fails and the gateway must not consume the payment.

## Why this is different from previous attempts

Previous patches trusted either:

- Minestom beacon menu properties,
- Bukkit `Beacon#getPrimaryEffect()` after `setPrimaryEffect(...)`, or
- whether a `/data merge block` command was dispatched.

Those checks were insufficient because payment could still be consumed while `/data get block` remained empty.

The new path makes the live Paper beacon tile the commit authority. If that direct write path fails, the action rejects rather than consuming payment.

## Expected behavior

After selecting a valid effect and confirming with a valid payment item:

```mcfunction
/data get block <x> <y> <z>
```

should include something like:

```nbt
primary_effect:"minecraft:haste"
```

If the NMS reflection path cannot write the live tile on the runtime Paper version, payment should remain in the beacon slot and the Paper console should contain `ServerMesh beacon NMS persistence failed...` diagnostics.

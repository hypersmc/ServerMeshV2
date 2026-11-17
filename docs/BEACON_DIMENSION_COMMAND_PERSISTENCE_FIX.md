# Beacon Dimension Command Persistence Fix

## Problem

Gateway beacon confirmation was validating payment and then attempting to persist the selected beacon effect through Bukkit's `Beacon` block-state API plus a `/data merge block` fallback.

Manual `/data get block` still showed no `primary_effect` field after a gateway confirm:

```nbt
{id:"minecraft:beacon",components:{},Levels:1}
```

This means the payment path was succeeding while the real beacon block entity was not being changed.

## Root cause addressed

The fallback command path wrapped every data command as:

```mcfunction
execute in <world.getKey()> run data merge block ...
```

`World#getKey()` is a Bukkit world key and is not guaranteed to be the vanilla dimension id accepted by `execute in`. For example, a normal Paper world may have a key/name such as `minecraft:world`, while the command parser expects `minecraft:overworld`.

If the wrapped command targets an invalid/non-matching dimension, Bukkit can still accept dispatching the command while the beacon at the intended coordinates is never modified.

## Fix

Beacon NBT fallback now attempts persistence in this order:

1. raw `data merge block ...` command,
2. `execute in minecraft:overworld|minecraft:the_nether|minecraft:the_end run ...` based on `World.Environment`,
3. `execute in <world.getKey()> run ...` only as a last fallback for custom setups.

After dispatching the data command, the Paper adapter now re-reads the beacon through Bukkit and requires the selected effect to be visible before returning success. If verification fails, the beacon confirm is rejected and the payment should not be consumed.

## Expected result

After confirming a beacon effect through the gateway, `/data get block <x> <y> <z>` on the Paper shard should show:

```nbt
primary_effect:"minecraft:<effect>"
```

If it still does not, the payment should no longer be consumed and the Paper log should contain a warning showing the failed beacon persistence location/effect.

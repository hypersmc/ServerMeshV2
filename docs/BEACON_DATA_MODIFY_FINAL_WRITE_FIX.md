# Beacon data modify final-write fix

Manual testing showed that Paper accepts the vanilla command:

```mcfunction
/data modify block <x> <y> <z> primary_effect set value "minecraft:haste"
```

and that this command correctly creates the beacon block entity `primary_effect` field.

Earlier ServerMesh fixes used `/data merge block` and also ran Bukkit/NMS beacon writes after the command path. That could report success while `/data get block` still showed no `primary_effect`, or it could overwrite a good command write with stale block-state data.

This pass changes beacon persistence so:

- Bukkit `Beacon#setPrimaryEffect` is only a preliminary side effect.
- The final authoritative write is the exact vanilla `data modify block ... primary_effect set value "minecraft:<effect>"` command shape proven manually.
- No experimental NMS writer runs after the command write.
- Beacon payment is consumed only if the command dispatch path succeeds.
- Console logging now prints every beacon data command ServerMesh dispatches.

This is still beacon-only and does not touch enchanting/anvil/loom/stonecutter behavior.

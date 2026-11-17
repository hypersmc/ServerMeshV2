# Beacon String NBT Persistence Fix

The previous beacon persistence fallback wrote selected beacon effects as compound values:

```nbt
primary_effect:{id:"minecraft:haste"}
```

Testing with `/data get block` on the target Paper/Minecraft version showed vanilla beacon selection is stored as a plain namespaced string:

```nbt
primary_effect:"minecraft:haste"
```

Because the fallback command used the wrong shape, the command could be accepted while the beacon block entity still did not contain the vanilla `primary_effect` field.

This patch changes the fallback writer to merge string-valued beacon fields:

```mcfunction
data merge block <x> <y> <z> {primary_effect:"minecraft:haste"}
```

and, when applicable:

```mcfunction
data merge block <x> <y> <z> {primary_effect:"minecraft:haste",secondary_effect:"minecraft:regeneration"}
```

If no secondary effect is selected, the existing `secondary_effect` field is removed.

Beacon remains Paper-authoritative: the gateway sends the selected effect and payment, Paper validates the beacon tier/payment/effects, writes the beacon block entity, and only then consumes payment.

The persistence method now always runs the vanilla data writer after attempting the Bukkit `Beacon` API. It intentionally does not return early from `Beacon#getPrimaryEffect()` matching, because the observed failure case showed the GUI/payment path could proceed while `/data get block` still had no `primary_effect` field.

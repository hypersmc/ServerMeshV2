# Beacon Effect Type Compile Hotfix

## Context

The beacon/anvil/enchanting/loom pass introduced Paper-side beacon snapshot code that read the current primary and secondary beacon effects directly into `PotionEffectType` variables.

On the target Paper API, `Beacon#getPrimaryEffect()` and `Beacon#getSecondaryEffect()` return active `PotionEffect` instances, not `PotionEffectType` values. Local Maven compilation therefore failed with:

```text
org.bukkit.potion.PotionEffect cannot be converted to org.bukkit.potion.PotionEffectType
```

## Fix

`ServerMeshPaperAdapterPlugin#computeBeaconWorkstation(...)` now extracts the effect type from the active effect:

- `beacon.getPrimaryEffect().getType()`
- `beacon.getSecondaryEffect().getType()`

Null checks are preserved for empty beacon state.

## Scope

This is a compile hotfix only. It does not change the authoritative beacon action flow, payment handling, GUI data contract, or any of the other workstation implementations.

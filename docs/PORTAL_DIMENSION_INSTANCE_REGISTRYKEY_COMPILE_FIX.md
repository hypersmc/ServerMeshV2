# Portal dimension instance RegistryKey compile fix

This fixes the Minestom API mismatch introduced by the first client-facing dimension type pass.

## Problem

The local Minestom version exposes dimension type constants such as `DimensionType.OVERWORLD` as `RegistryKey<DimensionType>`, and `InstanceManager#createInstanceContainer(...)` expects a `RegistryKey<DimensionType>` for dimension-typed instances.

The previous code attempted to pass a `DimensionType` value directly, which failed compilation:

```text
no suitable method found for createInstanceContainer(net.minestom.server.world.DimensionType)
```

## Fix

`GatewayDimensionInstances` now resolves and passes `RegistryKey<DimensionType>` values instead of `DimensionType` values.

Reflection-based lookup for Nether/End constants now accepts `RegistryKey<?>` fields and casts them to `RegistryKey<DimensionType>`.

## Notes

This keeps the existing startup logging so the gateway should still report which client-facing Minestom dimension key was used for each ServerMesh dimension.

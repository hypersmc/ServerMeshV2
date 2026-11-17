# Portal Client Dimension Key Fix

This patch fixes the gateway still exposing Nether as `minecraft:overworld` in the vanilla client F3 screen after portal transfer.

## Problem

The previous gateway dimension instance code tried to find public `DimensionType` constants such as `THE_NETHER` or `NETHER`. In the local Minestom version used by ServerMeshV2, those constants were not exposed that way, so Nether and End client-facing instances silently fell back to `DimensionType.OVERWORLD`.

That meant ServerMesh's mesh dimension state could be `minecraft:the_nether`, while the vanilla client still believed it was in `minecraft:overworld`.

## Fix

`GatewayDimensionInstances` now builds vanilla dimension type `RegistryKey<DimensionType>` values directly for:

- `minecraft:the_nether`
- `minecraft:the_end`

It first tries known public constants, then tries Minestom `RegistryKey` factory methods reflectively using both string keys and `NamespaceID` values. This avoids hard-coding one exact Minestom factory method name while still preventing silent overworld fallback.

If key construction still fails on a future Minestom API, the gateway now logs the available `RegistryKey` static factories to make the next API-specific fix straightforward.

## Expected runtime check

At gateway startup, the Nether instance log should no longer say it is using the overworld key. It should show something equivalent to:

```text
[gateway] created client mesh instance for dimension minecraft:the_nether using Minestom dimension type minecraft:the_nether
```

Then, after entering Nether, the vanilla debug screen should show:

```text
minecraft:the_nether
```

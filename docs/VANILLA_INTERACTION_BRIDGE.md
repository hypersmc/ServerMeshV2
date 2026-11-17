# Vanilla Interaction Bridge

This build adds the first simple right-click block interaction path for Paper-backed shards.

## Gateway behavior

The gateway now recognizes simple interactable blocks during the raw client block-placement packet path:

- doors
- trapdoors
- fence gates
- buttons
- levers

When the clicked block is one of those types, the gateway routes a semantic `BlockMutationRequest.INTERACT` to the owning shard instead of treating the click as a placement.

This keeps the single client session model intact:

```text
Minecraft client -> ServerMesh gateway -> owning Paper shard
```

## Paper adapter behavior

The Paper adapter handles `INTERACT` by toggling Bukkit block data:

- `Openable`: toggles open/closed
- `Powerable`: toggles powered/unpowered
- buttons auto-release after ~20 ticks

The adapter publishes a live block delta with the full Paper block-data string, for example:

```text
minecraft:oak_door[facing=north,half=lower,hinge=left,open=true,powered=false]
```

The gateway now parses these simple block-state strings and applies them to Minestom blocks so visual state changes can be shown immediately.

## Noise reduction

Paper native entity deltas can be produced even when no gateway player is online. The gateway now ignores Paper entity upserts while no gateway player is watching and suppresses mesh entity lifecycle logs unless `meshEntityLifecycleDebug=true`.

## Current limitations

This is only the first right-click layer. Still missing:

- chest/container GUI routing
- item use on blocks
- sneak-to-place-against-interactable behavior
- redstone correctness beyond basic button/lever state
- door upper/lower half full sync may still need extra neighbor deltas depending on client behavior
- vanilla placement state rules for stairs/slabs/logs/torches

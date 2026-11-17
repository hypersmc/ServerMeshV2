# Player Core State Foundation Compile Fix

This hotfix corrects two missing references introduced by the first player core foundation pass.

## Fixes

- `MeshGatewayServer` now constructs `PlayerPersistenceStore` immediately after loading `GatewayConfig`, before any player lifecycle listeners capture it.
- `BlockInteractionRouter` now imports Minestom `MinecraftServer` for the survival placement item-consumption tick scheduler.

## Behavior

No behavior was intentionally changed. This only wires the player persistence store that the new spawn/move/respawn/disconnect handlers already expected and fixes the missing scheduler import.

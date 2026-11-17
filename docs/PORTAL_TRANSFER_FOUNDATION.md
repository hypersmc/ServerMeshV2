# Portal Transfer Foundation

This pass adds the first conservative Phase 2 foundation for dimension/portal handling.

## What this implements

- Gateway-owned portal transfer detection for real vanilla portal blocks:
  - `minecraft:nether_portal`
  - `minecraft:end_portal`
- Nether direction rules:
  - overworld -> Nether
  - Nether -> overworld
- End direction rules:
  - non-End -> End
  - End -> configured ServerMesh spawn in the overworld
- Nether coordinate scaling through `PortalCoordinateMapper`:
  - overworld x/z -> Nether x/8, z/8
  - Nether x/z -> overworld x*8, z*8
- Target dimension shard validation before transfer.
- Target chunk prewarm before player attach.
- Per-dimension client-facing gateway instances so chunks from different mesh dimensions do not overwrite each other at the same x/z coordinates.
- Player mesh dimension switching through `PlayerDimensionManager`.
- Authority demote/promote around dimension transfer.
- Portal cooldown and warmup handling.
- Dimension-aware live block delta application for gateway client instances.
- Dimension-aware block placement/break local reads for players after transfer.

## Config

New gateway settings:

```json
"portalTransferEnabled": true,
"netherPortalTransferEnabled": true,
"endPortalTransferEnabled": true,
"netherPortalWarmupMillis": 4000,
"netherPortalCreativeWarmupMillis": 0,
"endPortalWarmupMillis": 0,
"portalTransferCooldownMillis": 4000,
"requirePortalTargetDimensionShard": true,
"portalTargetMinY": -64.0,
"portalTargetMaxY": 320.0
```

A portal transfer only runs when at least one shard route exists for the target dimension while `requirePortalTargetDimensionShard` is true. Example Nether route shape:

```json
{
  "shardId": "nether-main",
  "endpoint": "http://127.0.0.1:25612",
  "bounds": {
    "minX": -30000000,
    "maxX": 30000000,
    "minZ": -30000000,
    "maxZ": 30000000
  },
  "dimension": "minecraft:the_nether"
}
```

The Paper adapter serving that route should also be configured with the matching world/dimension, for example:

```yaml
world: world_nether
dimension: minecraft:the_nether
```

## Important limitations kept intentional in this pass

This is not the portal preview pocket. The preview illusion remains a later phase.

This pass keeps the Minestom registry dimension type conservative while separating ServerMesh dimensions into distinct gateway instances. That gives us isolated chunk layers and vanilla-client compatibility without depending on unverified Minestom Nether/End registry constants in this environment. A follow-up pass should map `minecraft:the_nether` and `minecraft:the_end` to proper client dimension registry types once the local Maven build confirms the exact Minestom API.

Entity streaming and shard lifecycle chunk replacement still mostly use the original primary gateway instance. Basic portal transfer and block routing after transfer are prepared, but target-dimension entity streaming/lifecycle hardening remains follow-up work.

## Next work

1. Compile/run locally and fix any Minestom API compile errors.
2. Add real client dimension type mapping if the current Minestom build exposes stable Nether/End dimension keys.
3. Move entity streaming and shard recovery chunk refresh fully onto `GatewayDimensionInstances`.
4. Add authoritative target portal search/creation on the Paper side.
5. Add portal-preview pocket manager after the transfer path is stable.


## Lifecycle hardening follow-up

See `PORTAL_DIMENSION_LIFECYCLE_HARDENING.md` for the fix that made shard offline/online recovery and portal transfer target selection use strict dimension+bounds ownership instead of nearest-shard fallback.

## Follow-up: route identity / entity stability

See `docs/PORTAL_ROUTE_IDENTITY_ENTITY_STABILITY_FIX.md` for the follow-up that prevents route-id/Paper-adapter-id mismatches from causing player handoff spam or entity blinking during the migration to real Paper-backed dimension shards.

## Follow-up: Preview pocket foundation

`PORTAL_PREVIEW_POCKET_FOUNDATION.md` adds a first per-player, visual-only Nether portal preview. This does not change the authoritative transfer model: Paper still resolves destinations and the gateway still performs the real dimension switch. Preview packets are client-only and are cleared on transfer/disconnect/move-away.


## Update: return portal/facing/preload

See `PORTAL_RETURN_PORTAL_FACING_PRELOAD_FIX.md` for the follow-up that adds target-chunk preload, destination portal reload, axis-aware Paper portal creation, and yaw based on the selected destination portal side.

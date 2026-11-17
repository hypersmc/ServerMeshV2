# Dimension-aware routing foundation

This change starts the Nether/End portal roadmap with a safe Phase 1 foundation only.
It does **not** implement the fake portal preview pocket yet and does **not** attempt
vanilla dimension transfer yet.

## Core rule

ServerMesh routing is now modeled as:

```text
dimension + x/z position -> shard/backend
```

Canonical dimension keys are:

- `minecraft:overworld`
- `minecraft:the_nether`
- `minecraft:the_end`

`MeshDimension` normalizes shorthand values such as `overworld`, `nether`, `the_nether`,
`end`, and `the_end` into canonical keys.

## Protocol/data contract additions

The common protocol now carries `dimension` on the key world/player/entity paths:

- `ShardRoute`
- `ChunkSnapshotRequest`
- `ChunkSnapshot`
- `PrewarmChunksRequest`
- `BlockMutationRequest`
- `BlockDelta`
- `BlockEntityRequest`
- `BlockEntityUpdateRequest`
- `BlockEntitySnapshot`
- `BlockEntityDelta`
- `EntityStreamRequest`
- `EntityStreamResponse`
- `EntityInteractionRequest`
- `EntityTransferRequest`
- `EntityDelta`
- `MeshEntitySnapshot`
- `PlayerSnapshot`
- `MeshPlayerSnapshot`
- `PlayerInputFrame`
- `PlayerStreamRequest`
- `PlayerStreamResponse`
- `PlayerAuthorityRequest`
- `PlayerShadowUpdateRequest`
- `PlayerRespawnRequest`
- `WorkstationActionRequest`
- `MeshNodeStatus`

Backward-compatible constructors remain where old code used position-only constructors.
Those constructors default to `minecraft:overworld`.

## Gateway foundation

Added `PlayerDimensionManager`.

The gateway now has an explicit per-player mesh dimension state. For now this starts as
`defaultDimension` or the persisted player dimension when restoring a location. Portal
transfer will later update this manager as the single source of truth for the player's
active mesh layer.

`RegionDirectory` now supports:

- `ownerForBlock(dimension, x, z)`
- `ownerForChunk(dimension, chunkX, chunkZ)`
- `shards(dimension)`

The old methods still exist and default to overworld.

## Cache isolation

`HttpMeshNodeClient` chunk cache keys now use `DimensionedChunkKey` instead of only packed
chunk x/z. This prevents Nether/End chunk snapshots from colliding with overworld chunks
when a shard/backend serves more than one mesh dimension.

`BlockEntityStore` now includes dimension in its internal block entity key so containers or
signs at the same x/y/z in different dimensions do not share cached state.

Live block and block-entity deltas now include dimension and validate ownership with
`dimension + position`.

## Paper node identity

Paper adapter config now has a `dimension` field. If not configured, it is inferred from the
world name where possible:

- `world` -> `minecraft:overworld`
- `world_nether` / `DIM-1` -> `minecraft:the_nether`
- `world_the_end` / `DIM1` -> `minecraft:the_end`

`/health` and persistent `MeshNodeStatus` include this dimension.

## Coordinate scaling foundation

Added `PortalCoordinateMapper`:

- overworld -> nether: x/z divided by 8
- nether -> overworld: x/z multiplied by 8
- all other dimension pairs: unchanged for now

## Config additions

Gateway:

```json
"defaultDimension": "minecraft:overworld",
"spawnDimension": "minecraft:overworld"
```

Each shard route now supports:

```json
"dimension": "minecraft:overworld"
```

Paper adapter:

```yaml
dimension: minecraft:overworld
```

Demo node JSON:

```json
"dimension": "minecraft:overworld"
```

## What this intentionally does not do yet

- No Nether/End portal transfer yet.
- No per-player fake portal preview pocket yet.
- No separate Minestom dimension instance switching yet.
- No End platform / End portal / End gateway special behavior yet.
- No fake target-dimension entities through portals yet.

## Next safe phase

Phase 2 should implement vanilla-correct portal transfer in a small vertical slice:

1. Detect portal entry/cooldown in the gateway.
2. Resolve source/target dimension.
3. Apply Nether 8:1 coordinate scaling.
4. Resolve/prewarm the target shard and target chunks.
5. Switch the player's active `PlayerDimensionManager` dimension.
6. Teleport into a safe target position.
7. Clear/refresh old dimension chunks and entity visibility.

Only after that should the fake portal preview pocket be added.

## Compile hotfix after initial Phase 1 zip

The first dimension-routing foundation zip had two gateway compile issues:

- `InterestWindowStreamer` normalized `dimension` by reassigning the method parameter and then captured it in an executor lambda. Java requires captured locals to be final/effectively final, so this now uses `normalizedDimension`.
- `EntityStreamManager` created a dimension-aware dropped-item `MeshEntitySnapshot` without the `itemStackData` argument. The constructor call now passes `null` for `itemStackData` before velocity values.

The real Paper adapter plugin config template also now includes:

```yaml
dimension: minecraft:overworld
```

The Paper plugin path is part of the dimension foundation. It reads `PaperNodeConfig.dimension`, exposes it in health/status, validates block mutations against it, and stamps snapshots/deltas/entities/player authority state with it. The standalone node JSON configs are not the only dimension-aware path.


## Follow-up: Portal transfer foundation

See `docs/PORTAL_TRANSFER_FOUNDATION.md` for the first conservative portal-transfer implementation built on top of this dimension-aware routing foundation.

## Follow-up: route identity / entity stability

See `docs/PORTAL_ROUTE_IDENTITY_ENTITY_STABILITY_FIX.md` for the follow-up that prevents route-id/Paper-adapter-id mismatches from causing player handoff spam or entity blinking during the migration to real Paper-backed dimension shards.

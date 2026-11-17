# ServerMeshV2 block entity basics

This build adds the first semantic block-entity path on top of the now-stable block-state pipeline.

## Scope

Implemented first-pass support:

- Sign text in chunk snapshots.
- Live sign text deltas from Paper to gateway.
- Single chest, trapped chest, and barrel inventory snapshots.
- Gateway-side block entity metadata cache.
- Right-click routing for chest/barrel/trapped chest through the owning Paper shard.
- A simple Minestom inventory window populated from Paper container contents.

This intentionally does not yet implement full vanilla container mutation sync. The inventory window is a read/open bridge for now. The next step is routing inventory click transactions back to Paper or using a Paper-authoritative container session model.

## Contract additions

Common records added:

- `BlockEntitySnapshot`
- `BlockEntityItemSnapshot`
- `BlockEntityRequest`
- `BlockEntityResponse`
- `BlockEntityDelta`

Node API additions:

- `POST /block/entity`
- persistent push `/block/entityDelta`

`ChunkSnapshot` now includes `blockEntities` while keeping the older constructors for compatibility with the standalone demo node.

## Current behavior

Paper adapter:

- Adds supported block entities to chunk snapshots while preserving full block data strings.
- Exposes `/block/entity` for the gateway to fetch authoritative sign/container data at a position.
- Pushes block entity deltas for sign changes and supported block-entity placements/breaks.

Gateway:

- Stores block entity snapshots per block position.
- Applies sign text to Minestom sign blocks via block entity tags and a sign block handler.
- Opens a simple chest-style inventory for chest/barrel/trapped chest interactions using Paper-provided contents.
- Clears cached block entity data when a shard goes unavailable.

## Test checklist

1. Start west/east Paper shards and the gateway.
2. Join through the gateway.
3. Place a sign on Paper-backed terrain, write text, and confirm it is visible through the gateway.
4. Restart the Paper shard and revisit the sign through the gateway.
5. Place a chest and a barrel, put a few basic items into them from the Paper side or normal gameplay path.
6. Right-click the chest/barrel through the gateway and verify a matching inventory window opens.
7. Restart Paper and the gateway, then verify sign text and container contents still snapshot correctly.
8. Take the owning shard offline and verify cached block entity state is cleared with the shard area.

## Known limitations

- Container windows are currently simple snapshot windows. Inventory clicks are not yet committed back to Paper.
- Double chests are not normalized yet; the first pass focuses on single chests and barrels.
- Furnaces, banners, skulls, lecterns, campfires, spawners, shulker boxes, and other rich block entities still need dedicated serializers.
- Sign text support sends the legacy sign tags required by Minestom's block-entity tag bridge. If a future Minestom/Paper version requires the newer front/back sign NBT structure, this should be expanded rather than replacing the semantic `BlockEntitySnapshot` contract.

## Hotfix: computed helper methods must not become JSON protocol fields

The first block-entity basics build accidentally used JavaBean-style helper names on `BlockEntitySnapshot`:

- `isSign()`
- `isContainer()`

Jackson treated those helper methods as serializable bean properties and emitted extra JSON fields named `sign` and `container`. The gateway then rejected chunk snapshots because those fields were not record components. The helpers are now renamed to non-JavaBean names:

- `hasSignTextData()`
- `hasContainerContents()`

The gateway, demo node, and Paper adapter ObjectMappers are also configured to ignore unknown protocol fields. That keeps chunk streaming tolerant during future rolling protocol changes instead of failing the entire chunk stream on an additive helper/metadata field.

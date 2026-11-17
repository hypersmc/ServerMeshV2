# ServerMeshV2 container interaction basics

This build extends the first block-entity pass from read-only snapshots into a Paper-authoritative
single-container write-back loop.

## Added protocol

New common records:

- `BlockEntityUpdateRequest`
- `BlockEntityUpdateResponse`

New endpoint:

- `POST /block/entity/update`

The request replaces the supported top-inventory contents of one Paper block entity with a whole-slot
snapshot from the gateway. This is intentionally whole-state for the first pass. The gateway lets
Minestom process vanilla-like inventory clicks locally, snapshots the resulting chest/barrel GUI, and
sends the final slot state to Paper instead of attempting to encode every individual click mode.

## Gateway behavior

When a player right-clicks a chest, trapped chest, or barrel through the gateway:

1. The gateway still asks the owning shard for `/block/entity`.
2. It opens a Minestom inventory populated from the Paper snapshot.
3. It records an open container session keyed by player and inventory instance.
4. Inventory click and close events trigger a `/block/entity/update` request.
5. Paper validates and applies the contents, then returns a fresh authoritative snapshot.
6. The gateway stores the response in `BlockEntityStore` and refreshes the open GUI only if no newer
   local click has already been sent.

## Paper behavior

The Paper adapter now:

- handles `POST /block/entity/update`,
- supports the same operation over persistent request/reply transport,
- validates every incoming item before clearing the real inventory,
- applies contents to supported containers only: chest, trapped chest, barrel,
- publishes a block-entity delta after a successful update,
- publishes a block-entity delta when a directly connected Paper player closes a supported container.

## Stale data guard

`BlockEntityStore` now ignores older `updatedAtMillis` snapshots for the same block position. Chunk
snapshots no longer wipe all cached block entities in a chunk before re-applying their own data, because
older chunk snapshots can arrive after live deltas or after a gateway container write-back.

## Known limitations

This is still a minimal gameplay bridge, not a full vanilla inventory/session implementation.

- Item metadata is not preserved yet; only material key and amount are bridged.
- Double chests are not normalized as a special case yet.
- Furnace progress, brewing stands, hoppers, shulker boxes, skulls, banners, lecterns, etc. are not part
  of this pass.
- Shift-click/drag behavior relies on Minestom's local inventory processing and then whole-inventory
  write-back. This is good enough for the next milestone but will need more exact session authority later.

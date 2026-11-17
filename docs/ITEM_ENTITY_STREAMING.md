# Item Entity Streaming MVP

Build: `ServerMeshV2-item-entity-streaming`

This build adds the first dropped-item path on top of the existing Paper entity delta bridge.

## What is included

- `MeshEntitySnapshot` now carries optional dropped-item payload data:
  - `item`: namespaced material key, for example `minecraft:diamond`
  - `itemAmount`: item stack count
- Paper snapshots native dropped item entities and includes their item stack in entity snapshots/deltas.
- The gateway spawns `minecraft:item` entities and applies the Minestom item metadata so dropped items render as the correct material instead of a generic/default item.
- Gateway nearby-item pickup is routed to Paper with `EntityInteractionRequest.PICKUP`.
- Paper removes the authoritative dropped item entity and pushes an entity remove delta.
- Gateway then gives the item stack to the local gateway player inventory and removes the client-facing entity.
- Gateway item drops from the main hand are routed to Paper by importing a `minecraft:item` entity into the owning shard.
- Gateway-applied item drops have a short local pickup grace window so the item does not instantly re-pick itself up before the player can see it.
- Entity handoff preserves item stack data when item entities cross shard boundaries.

## Current limitations

This is still an MVP, not a complete Paper-authoritative player inventory system.

- Pickup gives the item to the gateway-side player inventory after Paper confirms the item entity was removed.
- Full-inventory overflow is not handled yet.
- Item metadata/NBT/components are not serialized yet; only material and amount are carried.
- Dropped item velocity is not serialized yet.
- Paper pickup delay is not streamed to the gateway yet, except for the short local grace period on gateway-originated drops.
- Block breaking still uses the current mesh block mutation path and does not yet emulate survival drops/tools/loot tables.

## Recommended test steps

1. Put items in a chest through the gateway.
2. Drop an item from the player main hand with Q.
3. Confirm the item appears on the ground through the gateway.
4. Walk over the item and confirm it disappears and returns to inventory.
5. Repeat with a full-stack drop.
6. Restart the Paper shard while an item is on the ground and confirm the item reappears after resync.
7. Drop an item near the west/east boundary and watch for handoff behavior.

## Next likely fixes

- Preserve item NBT/components and custom names.
- Add dropped item velocity.
- Add full inventory overflow handling.
- Add real survival block drop behavior for block breaks.
- Move toward Paper-authoritative player inventories when pickup/drop semantics need to be exact.


## Follow-up: vanilla-feel drop motion

The follow-up build `ServerMeshV2-item-entity-vanilla-drop-fix` adds velocity to `MeshEntitySnapshot`, applies Paper velocity to gateway-rendered item/falling-block entities, and changes gateway Q/drop handling to spawn the item near the player's eye/hand with forward/upward velocity plus a small random spread. This makes gateway-originated drops feel much closer to vanilla instead of appearing almost stationary.

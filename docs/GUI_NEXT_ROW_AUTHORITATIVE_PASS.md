# GUI next-row authoritative pass

This pass continues the “no half-patches” container work by treating the next row
of GUI blocks as separate vanilla roles instead of forcing all of them through one
flat container path.

## Ender chest

Ender chests are no longer opened as a read-only visual shell. They now use a
player-scoped ServerMesh container snapshot:

- `minecraft:ender_chest` is routed to the owning Paper shard through the normal
  block-entity request/update flow.
- Contents are scoped by `playerId`, not by block position, so two players
  opening the same ender chest do not share each other's items.
- The gateway does not publish ender chest snapshots through the normal
  position-keyed block-entity store. That prevents a player-scoped inventory from
  leaking to other viewers at the same block position.
- The Paper adapter persists the player-scoped ender chest snapshot under the
  adapter plugin data folder.

This is intentionally modeled as a player-scoped container. It is not a normal
shared tile entity like a chest/barrel.

## Lectern

Lecterns now respect the block state before opening a GUI shell:

- A lectern with `has_book=false` does not open the fake lectern/book window.
- A lectern with a book can still open the current read-only visual shell.

This avoids the incorrect behavior where an empty lectern visually opened a book.
A future pass can route actual book placement/removal/page state through Paper.

## Crafter

Crafters now have an explicit storage-vs-display slot contract:

- Slots `0..8` are the Paper-authored writable crafter storage slots.
- Slot `9` is a read-only result preview slot.
- The preview slot is sent to the client but excluded from authoritative content
  hashes and write-back requests.
- The gateway cancels clicks on the crafter preview slot so the player cannot
  take or place ghost items there.
- Paper computes the preview from its real recipe lookup when available.
- Redstone changes near a crafter schedule block-entity refreshes and nearby item
  entity deltas so crafter redstone output can settle back into the mesh.

The important architectural change is the new shared helper:

```text
servermesh-common/src/main/java/com/servermesh/common/blockentity/BlockEntityContainerSlots.java
```

This helper separates writable storage slots from client-only display slots.
That keeps result previews from poisoning content hashes or being replayed into
Paper as storage.

## Dropper and dispenser

Dropper/dispenser inventory storage remains a normal 3x3 Paper-backed container,
but dispenser execution is now watched as a world-change source:

- `BlockDispenseEvent` schedules a source container refresh.
- It also schedules target-block deltas and short physics resyncs.
- This is especially important for dispenser bucket behavior, where Paper can
  place water/lava correctly but the gateway client previously missed the visual
  block update.

## Test focus

Manual tests should cover:

1. Ender chest open, add/remove items, close/reopen.
2. Two players opening the same ender chest block should not see each other's
   player-scoped contents.
3. Empty lectern should not open a book/window.
4. Crafter should show a result preview when the 3x3 input forms a valid recipe.
5. Crafter result preview slot should reject taking/placing items.
6. Crafter redstone output should still throw the item and then refresh its GUI.
7. Dropper should drop normally and refresh contents.
8. Dispenser with water/lava bucket should visually update the placed fluid block
   through the gateway and allow picking it back up afterward.

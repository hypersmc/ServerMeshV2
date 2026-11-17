# Block state test harness

The Paper adapter includes a repeatable block-state test platform for checking whether the mesh preserves Minecraft block states through:

- Paper chunk snapshots
- live block deltas
- gateway cache refreshes
- Paper shard restart
- gateway restart
- walking away and back into the chunk stream

## Command

Run this on the Paper shard console or as an op on the Paper server:

```text
/servermeshpaper testblocks
```

By default, the command chooses a safe position inside the shard bounds. From console, it uses the beginning of the configured region. From an in-game Paper player, it uses a position near that player.

You can specify an exact origin:

```text
/servermeshpaper testblocks 32 80 0
```

Clear the same area with:

```text
/servermeshpaper testblocks clear 32 80 0
```

## What it places

The platform covers the block-state categories that have caused issues so far:

- doors in four facings, open and closed
- trapdoors, top/bottom and open/closed
- fence gates, open/closed
- slabs: bottom, top, double, waterlogged
- stairs: bottom/top plus inner/outer shapes
- logs with X/Y/Z axis
- directional blocks such as furnace, chest, ladder
- levers and buttons with powered/unpowered states
- beds with foot/head parts
- tall plants with upper/lower halves
- signs and hanging blocks
- one explicit waterlogged trapdoor

## Recommended test pass

1. Start Paper shard and gateway.
2. Run `/servermeshpaper testblocks <x> <y> <z>` on the Paper shard.
3. Join through the gateway and look at the platform.
4. Restart the Paper shard.
5. Confirm the platform still looks identical after the gateway reloads the chunk.
6. Restart the gateway.
7. Confirm the platform still looks identical from a fresh chunk snapshot.
8. Walk far enough away to unload the area, then walk back.
9. Confirm stateful blocks still preserve their state.

## Notes

This test harness does not prove every vanilla placement rule yet. It is focused on serialization and replication of final block states. If a block looks correct on Paper but wrong through the gateway after restart or chunk reload, the bug is likely in the snapshot/parser path. If it looks correct after restart but wrong immediately after interaction, the bug is likely in the live delta path.

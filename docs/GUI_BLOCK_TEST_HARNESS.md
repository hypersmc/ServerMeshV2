# GUI block test harness

Build: `ServerMeshV2-gui-block-correct-window-pass`

This build expands the existing Paper adapter command:

```text
/servermeshpaper testblocks [x y z]
/servermeshpaper testblocks clear [x y z]
```

The command still places the original stateful block test platform, and it also places a focused GUI/block-entity grid below it.

## Inventory-bearing GUI blocks placed

These blocks are Bukkit `Container` block entities and are part of the ServerMesh mesh-container open/write-back path:

- chest
- trapped chest
- barrel
- shulker box
- white shulker box
- furnace
- blast furnace
- smoker
- brewing stand
- hopper
- dispenser
- dropper
- crafter

The test harness seeds these containers with sample items. Through the gateway, each supported container should:

1. open from the grid,
2. use the closest matching vanilla client window type,
3. show its seeded contents,
4. accept item movement/write-back where the slot layout is inventory-like,
5. live-refresh for other viewers,
6. reject stale overwrites,
7. persist through Paper restart.

## Correct-window pass

The first GUI harness opened every Paper-backed container as a generic chest-sized window. That made the upper/red grid look wrong even when the backing inventory existed.

The gateway now maps block type to the matching Minestom/vanilla window where available:

- furnace -> furnace window
- blast furnace -> blast furnace window
- smoker -> smoker window
- brewing stand -> brewing stand window
- hopper -> hopper window
- dispenser/dropper -> 3x3 window
- crafter -> crafter 3x3 window when available, otherwise 3x3 fallback
- shulker boxes -> shulker box window when available, otherwise 3-row fallback

## Visual GUI shells

Some blocks have vanilla GUIs but are not simple persistent `Container` block entities for this bridge. They now open a correct-looking local gateway GUI shell instead of doing nothing:

- lectern
- ender chest
- crafting table
- cartography table
- smithing table
- stonecutter
- grindstone
- loom
- anvil
- enchanting table
- beacon

These are intentionally **read-only visual shells** in this pass. They are useful for testing that the gateway opens the correct client window, but their special logic is not complete yet. For example, the anvil window opens, but Paper-authoritative rename/repair cost handling is not implemented yet.

`jukebox` is not treated as a GUI block because vanilla jukeboxes do not open an inventory window; they are special right-click interaction blocks.

## Gateway change

The gateway now routes right-click open requests through two paths:

1. Paper-backed mesh containers for real container block entities.
2. Local read-only visual GUI shells for non-container GUI blocks.

The Paper-backed path keeps the existing revision/content-hash stale protection. The visual shell path cancels clicks and does not write state back to Paper, so items cannot be lost into an unfinished fake workstation.

## Suggested test pass

1. Run `/servermeshpaper testblocks x y z` on the Paper shard.
2. Join through the gateway.
3. Open every inventory-bearing block in the grid.
4. Verify the top/red grid now opens the correct vanilla-shaped window instead of a generic chest window.
5. Move items in/out of the Paper-backed containers and close/reopen.
6. Open the same Paper-backed block with two players and verify live sync/stale protection.
7. Restart Paper and verify persistent container contents survive.
8. Treat read-only visual GUI shells as the next per-block backlog for real logic.

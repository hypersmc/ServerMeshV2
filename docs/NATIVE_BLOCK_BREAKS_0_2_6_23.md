# Native Paper block breaking and paired drops (0.2.6.23)

Live test feedback: creative breaks sometimes emitted the block itself; survival doors only dropped reliably when broken from one half.

## Changes

- Local breaks on the controlling Paper-owned player now use Bukkit Player.breakBlock. Paper handles the actual block's destruction hooks, game mode, loot tables, enchantments, tool durability, inventory/container behavior and cancellable BlockBreakEvent. A missing, standby or mismatched game-mode backend is rejected rather than silently performing a native break with the wrong player.
- Gateway marks these requests using the existing paperInventoryAuthority field and does not apply its own tool durability after a Paper-owned break.
- Shard-only/portal fallback captures the structure's loot once before either half disappears, removes the non-loot half without intermediate physics, then removes the canonical loot half and emits captured loot only after both are removed. Doors/tall bisected plants use the lower half, beds the head. Creative suppresses ordinary paired loot. Waterlogged halves restore water. A filled shulker fallback captures the packed item instead of dropping an empty box.
- Both affected coordinates are published through the existing authoritative reconciliation path. Block-entity cleanup and item/physics resync cover both halves. Already-air requests are rejected to avoid a second durability charge.
- Cross-owner beds are rejected; this does not add a distributed multi-shard mutation protocol.

## Deployment and live validation

Deploy matching Gateway and Paper adapter JARs. No configuration change.

- Creative: stone, logs, glass, doors (both halves), beds (both ends), tall plants. No ordinary block item.
- Creative: filled/empty chest, barrel, furnace, hopper and shulker box. Ordinary containers release contents, not their own item; a filled shulker drops the packed box. Check exact item counts and data.
- Survival: break each door half, each bed end, and tall plants. Confirm both halves disappear and the applicable vanilla loot appears once. Use appropriate tools for blocks that require them.
- Survival: test Silk Touch, Fortune and tool durability on local Paper-owned breaks; verify no double durability charge. Check plugin-cancelled break events and repeated clicks against an already-air coordinate.
- Re-test gate/door prediction and centered reconnect titles. Test fallback separately, including portal and shard-boundary scenarios.

Unit tests exercise request compatibility, game-mode admission, canonical loot-half selection, ordering and suppression of drops after incomplete pair removal. They do not execute a real Minecraft world. Native Paper semantics apply only to local controlling backend players; remote/legacy fallback retains approximate loot/tool semantics and needs live validation, particularly for specialized containers and cross-shard structures.

# Stateful block pipeline

This build changes the block path from "material only" to "state-first".

## Why

Many vanilla blocks are not represented correctly by only their material key:

- doors need half/facing/hinge/open/powered
- slabs need top/bottom/double
- stairs need facing/half/shape/waterlogged
- logs/pillars need axis
- trapdoors/fence gates/buttons/levers need facing/open/powered/attachment
- beds and two-block plants need paired block state
- leaves/redstone/waterlogged blocks need their full state preserved across snapshot reloads

If the mesh loses those properties, blocks may look correct live but rebuild incorrectly after chunk refresh or shard restart.

## What changed

### Common API

`BlockMutationRequest` now carries placement context from the client:

- clicked face
- player yaw
- cursor X/Y/Z within the clicked block
- inside-block flag

### Gateway

The gateway now:

- sends placement cursor context to the node adapter
- avoids optimistic one-block placement for known state-heavy blocks
- places into replaceable clicked blocks instead of always placing adjacent
- parses full block state strings with Minestom `Block.fromState(...)` first
- falls back to base block instead of rendering unknown state as stone

### Paper adapter

The Paper adapter now:

- returns full Bukkit `BlockData#getAsString(true)` in chunk snapshots and live deltas
- configures placement state for common stateful block families
- places beds as paired foot/head blocks
- places two-high plants as paired lower/upper blocks
- configures slabs, stairs, trapdoors, logs/pillars, directional blocks, rotatable blocks, attachable blocks, hanging blocks, and waterlogged blocks from client placement context

## Still not perfect vanilla

This is a broad state-preservation pass, not a full vanilla placement engine yet. Remaining gaps include:

- exact stair corner/inner/outer shape computation
- slab self-replacement into double slabs
- redstone neighbor behavior beyond Paper's normal physics
- item-specific placement behavior for every special block
- containers/GUI blocks
- block entity NBT serialization for signs/chests/etc.

The important improvement is that stateful block data should now survive:

- full Paper chunk snapshots
- live block deltas
- shard restart/recovery
- gateway chunk refresh
- most simple placement actions

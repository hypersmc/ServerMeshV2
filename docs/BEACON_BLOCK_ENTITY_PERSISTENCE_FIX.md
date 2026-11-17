# Beacon Block Entity Persistence Fix

## Problem

Beacon payment validation was fixed, but selecting/confirming an effect still did not make the
beacon keep its selected primary/secondary effect. Manual `/data get block` checks showed vanilla
beacon data such as `primary_effect` on a directly configured beacon, while the mesh-configured
beacon could still behave like the selection only lived in temporary GUI/session state.

## Fix

Beacon confirmation now treats the Paper block entity as the authoritative persistence target before
payment is consumed.

The Paper adapter now:

1. Tries the Bukkit `Beacon#setPrimaryEffect` / `setSecondaryEffect` block-state API first.
2. Re-reads the block state and accepts the commit only if the selected effects are visible from the
   block entity.
3. Falls back to writing vanilla beacon block entity data with the server `data merge block` command:
   `primary_effect:{id:"minecraft:<effect>"}` and, when needed,
   `secondary_effect:{id:"minecraft:<effect>"}`.
4. Removes `secondary_effect` from the block entity when no secondary effect was selected.
5. Only consumes payment after the effect has been persisted to the beacon block entity path.

The mesh beacon selection cache remains only a display/session helper. It is updated after the block
entity write succeeds; it is no longer treated as the authoritative persistence mechanism.

## Manual test

1. Open a gateway-backed beacon.
2. Insert a valid payment item.
3. Select a valid primary effect and confirm.
4. Run `/data get block <x> <y> <z>` on the Paper shard.
5. Expected: the beacon has `primary_effect:{id:"minecraft:<selected>"}`.
6. Payment should only be consumed if the selected effect was persisted.

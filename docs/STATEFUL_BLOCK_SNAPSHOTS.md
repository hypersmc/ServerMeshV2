# Stateful block snapshots

Paper chunk snapshots now send full Bukkit `BlockData#getAsString(true)` values instead of only material keys.

This is required for normal-world restart/resync correctness. Blocks such as doors, trapdoors, stairs, slabs,
leaves, waterlogged blocks, and other stateful blocks cannot be reconstructed from only `minecraft:<material>`.
For example, both halves of a door must preserve `half`, `facing`, `hinge`, `open`, and `powered`.

This fix primarily targets cases where a Paper shard is restarted or a gateway has to rebuild a chunk from a
fresh snapshot. Live deltas already carried full block data; full snapshots now do the same.

Tradeoff: JSON chunk snapshots are larger. This is acceptable for the current Paper spike and is another reason
persistent binary/chunk-section transport should replace HTTP JSON chunk snapshots later.

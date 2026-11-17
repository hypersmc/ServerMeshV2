# Portal facing and biome pipeline fix

This pass tightens the portal-preview side contract and starts carrying biome data in chunk snapshots.

## Portal side/facing

`PortalResolveRequest` now includes `sourcePortalAxis` in addition to the existing source-side normal. The axis plus normal together describe the source portal face being viewed/entered:

- `axis=x` means the portal plane is spread along X and faces `+Z/-Z`.
- `axis=z` means the portal plane is spread along Z and faces `+X/-X`.

The gateway now sends this for both preview resolves and real transfer resolves. The Paper resolver uses it to:

1. Prefer an existing destination portal side that matches the source portal's front/back side when the axes match.
2. Fall back to player/request yaw when the destination portal has the other axis.
3. Create new destination portals with the same axis as the source portal where possible.

This makes preview sampling less dependent on the player's current position and more dependent on the actual portal face being viewed.

## Biomes

Added `ChunkBiome` to the common world protocol and added biome samples to `ChunkSnapshot`.

The Paper adapter now samples biome keys from the served Bukkit world at 4-block intervals through the configured snapshot Y range. The gateway applies those samples when the running Minestom version exposes a compatible `setBiome(int, int, int, ...)` method. That application is intentionally reflective and fail-soft because the Minestom biome API changed across versions.

This is primarily for real streamed chunks and dimension transfer chunks. Per-player portal preview still uses fake block changes; vanilla clients do not expose a simple per-player block-change-style biome packet for a tiny portal aperture, so preview biome visuals remain limited until we add a chunk/section-level preview renderer.

## Notes

The user's current `gateway.json` shard setup was preserved.

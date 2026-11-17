# Authority hold exact-position/no-fallback fix

This pass removes the safe-join timeout that moved held players to the configured spawn.

## Behavior

- A hold remains tied to the original dimension, exact position, and most-specific authority shard.
- There is no timeout-based spawn fallback.
- The configured spawn is only the normal initial position for a player who has no persisted location.
- Release requires direct health checks and authoritative snapshots for the protected center and collision-radius chunks.
- Prepared chunks are explicitly resent after switching from the local holding instance to the real mesh instance.
- If the final switch or chunk refresh fails, the player returns to the holding instance and the protected position is retained.
- Held players receive separate local positions 1,024 blocks apart so they do not overlap or render one another.

The legacy `safeJoinFallbackTimeoutMillis` and `safeJoinFallbackToSpawn` config keys remain accepted for compatibility, but are ignored and default to `0`/`false`.

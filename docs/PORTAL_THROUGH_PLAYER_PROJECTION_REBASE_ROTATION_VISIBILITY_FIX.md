# Portal Through-Player Projection Rebase, Rotation, and Visibility Fix

This build intentionally rebases the portal-projected player path back onto the first fake-player packet implementation where player movement/position tracking was working.

## Why

Later live-state and packet-driven rewrites changed the movement pipeline too much. The correct direction is to preserve the working fake-player spawn/profile and movement update path, then add only small fixes for the parts that were actually broken.

## Changes

- Kept the original working fake-player profile/spawn path.
- Kept the original `Entity#teleport(...)` position update path for projected players.
- Added a minimal viewer-local head-look packet after spawn/update.
- Avoided broad entity rotation/relative-move packets that can fight position updates.
- Added `portalThroughPlayerProjectionMissingGraceMillis` so player projections unload faster than mob projections when no longer visible through the active portal projection.

## Scope

This does not add attack routing and does not change through-portal block placement/breaking/inventories.

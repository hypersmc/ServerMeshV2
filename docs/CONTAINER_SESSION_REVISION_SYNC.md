# Container Session Revision Sync

This build fixes the first stale multi-viewer container bug in the ServerMesh block-entity bridge.

## Problem

The first container bridge opened a gateway-side Minestom inventory from a Paper snapshot and wrote the
whole top inventory back to Paper after clicks/close. That worked for one player, but two players opening
the same chest/barrel had independent snapshots:

- changes made by player A were not pushed into player B's still-open GUI
- when player B closed an older view, B could overwrite A's newer Paper state

## Fix

Block entity snapshots now carry a Paper-owned `revision` field. Gateway container updates include the
`baseRevision` that the GUI was opened/refreshed from.

Paper behavior:

- assigns a stable revision to each supported block entity
- bumps the revision whenever it accepts a container update or emits a live block-entity delta
- rejects stale gateway writes where `baseRevision < currentRevision`
- returns the current authoritative snapshot on stale rejection

Gateway behavior:

- tracks all open container sessions by block position
- refreshes every matching open GUI when a newer authoritative block-entity snapshot arrives
- skips remote refresh while that specific session has an in-flight local write
- refreshes stale sessions from Paper instead of allowing a close/disconnect to overwrite newer state

## Current scope

This is still a whole-container sync model for the first MVP. It is meant for single chests, trapped
chests, and barrels. It does not yet implement true vanilla container transactions, double chest merging,
or item-entity visibility for dropped items.

## Test focus

1. Open the same chest/barrel with two gateway players.
2. Move an item with player A and keep both GUIs open.
3. Verify player B's GUI updates while still open.
4. Move a different item with player B.
5. Close/reopen both inventories and restart Paper.
6. Verify neither player overwrote the other's newer changes.

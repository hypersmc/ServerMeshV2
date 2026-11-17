# Inventory authority hardening

Build target: `ServerMeshV2-inventory-authority-hardening`

This build does not start a new inventory model. It hardens the existing
Paper-authoritative container contract so the current subsystem can be finished
before moving to another gameplay area.

## Authority contract

Paper remains authoritative for supported block entity inventories:

- single chest
- trapped chest
- barrel

The gateway may locally preview vanilla inventory clicks for responsiveness, but
Paper must accept the final container contents before they become authoritative.

## Hardening added in this build

### Dirty-only write-back

The gateway no longer writes a container back to Paper just because a GUI closes
or a passive viewer was open. It fingerprints the open top inventory and only
sends `/block/entity/update` if the top inventory differs from the last
Paper-authoritative snapshot.

This removes an important class of bugs where an old/passive open window could
re-save an unchanged snapshot and participate in a last-close-wins race.

### Base content fingerprints

`BlockEntityUpdateRequest` now carries:

- `baseRevision`
- `baseContentHash`
- `updateContentHash`

Paper computes its own current container fingerprint before applying the update.
If the gateway's base content hash does not match Paper's live content hash,
Paper rejects the update as stale and returns the current snapshot.

Revision checks still exist. The content hash is a second guardrail so stale
writes are rejected even if revision state is reset, weird, or otherwise not
sufficient.

### Stale response behavior

When Paper rejects an update as stale, the gateway now refreshes the player from
Paper's snapshot and does **not** replay queued local edits on top of the newer
Paper state.

That is intentionally conservative. It is better for an old click to be visibly
rejected/refreshed than to duplicate, delete, or overwrite another player's
newer container state.

### Passive preview guard

The gateway still previews one player's local container changes to other open
viewers for responsiveness. Those previewed windows are now marked as display
previews, not local edits. If a passive viewer closes before the authoritative
Paper delta arrives, the gateway does not treat that preview as a dirty local
change that needs to be written back.

### Metadata-safe container drops

Top-container slot drops now carry the previous Paper item payload when possible,
so dropping an item from a Paper-backed chest/barrel has a better chance of
preserving Paper item metadata through the dropped-item import path.

## Test checklist

Use this checklist before moving to another subsystem:

1. One player opens a single chest through the gateway.
2. Insert normal items, close, reopen, verify contents.
3. Shift-click items into the chest.
4. Shift-click items out of the chest.
5. Drag stacks across multiple slots.
6. Split stacks with right click.
7. Use number-key/hotbar swaps.
8. Drop an item from a top container slot.
9. Open the same chest with two gateway players.
10. Player A changes a slot; Player B sees the update quickly.
11. Player B closes without editing; Player A's change must remain.
12. Player A and B make different edits at the same time; stale writes must be
    rejected/refreshed, not silently overwrite newer Paper state.
13. Restart Paper and verify the final container contents persist.
14. Restart the gateway and verify the container resyncs from Paper.

## Still intentionally not finished here

These remain separate follow-up tasks after the container authority subsystem is
verified:

- full Paper-authoritative player inventory/session state
- cursor item serialization and authoritative cursor transactions
- full metadata rendering inside Minestom inventories
- double chest normalization
- hopper/container automation
- all non-container block entities

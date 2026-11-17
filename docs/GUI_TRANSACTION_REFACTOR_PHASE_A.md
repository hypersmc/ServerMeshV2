# GUI Transaction Refactor - Phase A

This pass continues the container/GUI cleanup after the slot-structure fix.

## Scope

The goal was to reduce the amount of inventory transaction code embedded directly in
`BlockInteractionRouter` without changing the working shift-click behaviour from the
previous build.

## New gateway inventory classes

Package: `com.servermesh.gateway.inventory`

- `ContainerSession`
  - Tracks one player's open Paper-backed container window.
  - Owns authoritative revision/hash bookkeeping, in-flight sync state, queued sync state,
    local-dirty flags, and pending top-slot drop metadata.

- `PendingInventoryDrop`
  - Captures a top-container drop before Minestom mutates the window.
  - The router still consumes it after the click to spawn the item through the owning Paper shard.

- `ItemMoveResult`
  - Small transfer result object for deterministic gateway-side moves.

- `ItemStackTransfer`
  - Centralizes deterministic stack movement, stack comparison, max-stack handling,
    amount copy/decrement helpers, and material-key extraction.

- `ContainerShiftTransactionHandler`
  - Owns the special-container shift-click transaction path.
  - Cancels Minestom's original shift-click for furnace-family and brewing stand windows.
  - Proves the source player slot before any mutation.
  - Treats Minestom player inventory slots as:
    - hotbar: `0..8`
    - main inventory: `9..35`
  - Uses raw-window conversion only as a fallback.
  - Moves source removal and destination insertion as one local transaction before the normal
    Paper-authoritative write-back.

Existing helper classes from the previous build remain:

- `GatewayInventorySlots`
- `SpecialGuiRules`

## Router changes

`BlockInteractionRouter` still owns high-level routing, Paper sync, stale-state handling,
preview broadcasting, close/disconnect handling, and item drop routing.

The following moved out of the router:

- `ContainerSession` state class
- `PendingInventoryDrop`
- deterministic shift-click source-slot resolution
- deterministic item transfer helpers
- shift-click special-container routing logic

The router now delegates shift-click handling to `ContainerShiftTransactionHandler` and only reacts to the result:

- unchanged/rejected transaction: refresh player inventory + container from authoritative state
- changed transaction: mark dirty, broadcast preview, and submit Paper-authoritative sync

## Behaviour intentionally preserved

This pass is mostly structural. It should preserve the working behaviour from
`GUI_TRANSACTION_SLOT_STRUCTURE_FIX`:

- hotbar shift-click is not interpreted as a raw furnace top slot
- player source stack must be proven before mutation
- unproven source slots refresh instead of guessing
- empty furnace output clicks are cancelled locally
- non-empty furnace output clicks remain possible so smelted results can be taken

## Why this is still not the final model

The gateway still sends whole-container state updates to Paper. That is the current
Paper-authoritative layer and it is protected by revision/content hashes, but the next
step should be a narrower transaction contract so Paper can validate click semantics
instead of only validating final slot state.

Recommended next step:

1. Add a common transaction request/response DTO for container clicks.
2. Route special transactions to Paper as semantic actions when practical.
3. Keep whole-state write-back as a fallback for simple chest/barrel movement.
4. Extend snapshots with furnace/brewing progress properties so GUI animation does not depend only on item snapshots.

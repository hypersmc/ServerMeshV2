# Crafting Table Deterministic Shift-Click Fix

## Problem

Through the gateway, shift-clicking items from the player inventory into a crafting
 table could consume/eat items in the client GUI. The crafting table is a transient
 Paper-authoritative workstation, not a real Minestom backing container. Letting
 Minestom's local shift-click handling mutate the player inventory and fake input
 grid before Paper evaluated the state could race a preview/refresh response and
 lose the item from the user's perspective.

## Fix

Added `WorkstationShiftTransactionHandler` for deterministic shift-click handling
on Paper-authoritative workstation windows. The handler is currently scoped to the
crafting table, where the bug was confirmed.

For crafting tables ServerMesh now:

1. Cancels the local Minestom shift-click transaction.
2. Proves the clicked player inventory source slot before removing anything.
3. Moves items into the 3x3 crafting input slots using ServerMesh's own stack
   transfer helpers.
4. Supports shift-clicking crafting-grid input slots back to the player inventory.
5. Sends a Paper-authoritative `evaluate` after the deterministic local move.

Result/output slot handling remains Paper-authoritative through the existing
`take-result` path.

## Notes

This is intentionally not applied to every workstation family yet. Anvil,
enchanting, loom, beacon, and stonecutter each have specialized menu semantics
and should only be moved onto deterministic shift routing after targeted testing.

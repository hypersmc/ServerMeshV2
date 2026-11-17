# Crafter Result Preview Protocol Slot Fix

The crafter preview was still empty even though the storage slots and redstone output worked.

Root cause:

- Paper can compute the result from the real 3x3 crafter matrix.
- ServerMesh was sending that preview as `BlockEntityItemSnapshot` slot `9`.
- Minestom's `InventoryType.CRAFTER_3X3` only exposes the 9 writable matrix slots through its normal `Inventory` storage model.
- The vanilla client still renders a separate result/preview slot at window slot `9`, but that slot is client-display state, not gateway storage.

Fix:

- Added `gateway.inventory.CrafterPreviewBridge`.
- Crafter result preview is now sent with a direct `SetSlotPacket` to the open window's slot `9`.
- The slot remains Paper-generated and read-only.
- Writable snapshots and content hashes still only include the real crafter storage slots `0..8`.
- Paper preview calculation now uses direct Bukkit/Paper recipe APIs instead of reflective lookup:
  - `Bukkit.getCraftingRecipe(...)`
  - fallback: `Bukkit.craftItemResult(...)`
  - fallback: `Bukkit.craftItem(...)`

This keeps the crafter model split correctly:

- slots `0..8`: Paper-backed crafter storage
- slot `9`: Paper-computed, gateway-rendered, client-only preview display

# Crafter Preview Raw Slot Fix

The previous crafter preview patch sent the Paper-computed result preview to raw window slot `9`.
That was wrong for the vanilla crafter menu.

The crafter has nine writable storage slots, but the preview slot is not immediately after them on the protocol menu slot list. Mojang's crafter menu orders the slots as:

- `0..8`: crafter storage/input matrix
- `9..44`: player inventory + hotbar
- `45`: non-interactive result preview

Because ServerMesh was sending the preview to raw slot `9`, the client rendered the preview in the first player-inventory slot. This could look like an item appeared in the player's inventory instead of in the crafter output preview.

## Current contract

`BlockEntityContainerSlots` now separates the two meanings:

- `CRAFTER_RESULT_PREVIEW_LOGICAL_SLOT = 9`
  - ServerMesh snapshot-only slot used for the Paper-computed preview.
  - Excluded from write-back to Paper.
- `CRAFTER_RESULT_PREVIEW_PROTOCOL_SLOT = 45`
  - Raw menu slot used only by the gateway to render the client-side preview.

`CrafterPreviewBridge` now sends the preview item to raw menu slot `45`.

Do not collapse these two concepts back into one slot constant. The logical snapshot slot and the vanilla protocol slot are intentionally different.

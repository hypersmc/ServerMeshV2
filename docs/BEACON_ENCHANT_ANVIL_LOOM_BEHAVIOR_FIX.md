# Beacon / Enchanting / Anvil / Loom behavior fix

Follow-up to the first Beacon, Enchanting Table, Anvil and Loom workstation pass.

## Problems observed

- Beacon detected pyramid tiers and consumed payment, but the selected effects did not visibly stick and no gateway-side effect was applied to the connected player.
- Enchanting table offered nothing at zero bookshelf power, even though vanilla tables can still generate low-level offers without bookshelves. Button clicks could also be lost if they happened while a previous evaluation request was still in flight.
- Anvil inputs could disappear immediately after being placed, especially if the player inserted items before the initial open/evaluate response returned.
- Loom preview showed colored/patterned output, but taking the result gave a stock banner because banner pattern metadata was not part of the structured gateway item contract.

## Fixes

### Workstation in-flight action queue

The gateway now queues the actual workstation action while a Paper request is in flight instead of reducing every later action to a generic refresh. This matters for GUI button actions such as enchant buttons, beacon confirmation and loom pattern selection.

If an old evaluate response returns while a newer local click/action is queued, the gateway skips applying that stale snapshot so it cannot erase freshly placed input items. The queued action is then sent with the current gateway slots.

### Enchanting table

Offer generation no longer requires bookshelf power greater than zero and no longer requires lapis to be present just to display offers. Lapis is still validated when the player actually clicks an enchantment button.

### Loom banner metadata

Added `BannerPatternItemData` as shared structured item metadata. Paper now exports banner pattern layers into `BlockEntityItemSnapshot.itemData`, the gateway applies them to Minestom `DataComponents.BANNER_PATTERNS`, and gateway-originated banner stacks preserve that metadata when routed back to Paper.

### Beacon effects

Paper still persists the beacon's selected primary/secondary effects authoritatively. The gateway also applies the selected effect to the connected Minestom player as a best-effort bridge, because the real player is connected to the gateway and not to the Paper shard that normally performs beacon ticking.

This is still a temporary bridge until player state/effect authority is modeled properly across Paper and the gateway.

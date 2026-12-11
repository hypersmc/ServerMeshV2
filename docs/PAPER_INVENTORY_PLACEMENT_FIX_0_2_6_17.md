# 0.2.6.17 — Paper-owned inventory and block placement consistency

## Symptoms reproduced by reporter

- After removing a hotbar item from a slot, Gateway may still be able to place
  that block as though it remained in the slot.
- Some interactable blocks (doors, trapdoors, chest/container surfaces etc.)
  prevent normal block placement when the player wants to crouch-place against them.
- Gateway's displayed inventory and the authoritative Paper inventory can diverge.

## Root cause (previous behavior)

Gateway correctly forwarded creative inventory actions, hotbar changes and
window-0 clicks to the real Paper player over the private backend Minecraft
connection, but its custom block-mutation router still decided the held block
type from **Minestom's shadow inventory**, which is only asynchronously
updated by Paper's inventory packets.

After a successful custom \`PLACE\`, Gateway also decremented its own local
inventory copy, while Paper made the world change directly and did not
decrement its real \`CraftPlayer\` inventory. That produced inconsistent
inventory authority, particularly after creative slot edits and reconnects.

Separately, right-clicking an interactable block always followed Gateway's
open/toggle branch, even when the player was sneaking to place a block against
the interactable surface.

## Fix

- Gateway resolves the *currently controlling* Paper inventory authority
  session. An ordinary placement against its own shard now explicitly marks
  the mutation with the hand (\`MAIN_HAND\`/\`OFF_HAND\`) and Paper authority.
- Gateway no longer rejects this action because its shadow hotbar slot is
  empty, no longer sends an optimistic ghost block for Paper-owned inventory,
  and no longer decreases the Minestom shadow after a successful placement.
- Paper looks up the **actual active Bukkit Player** by UUID and reads the
  actual held item from the requested hand on its main thread.
  It rejects empty/non-block stacks, uses the **Paper-held material**
  instead of the Gateway's stale guess, and rejects occupied placement
  targets. A successful Survival placement decrements only Paper's item
  stack. Creative placements do not consume items.
- \`player.updateInventory()\` sends the authoritative correction back through
  the existing Paper→Gateway private player packet relay; a rejected use
  also resends inventory to correct ghost items.
- Paper listens to accepted `InventoryCreativeEvent` changes on an active
  backend CraftPlayer and resends its authoritative inventory next tick,
  so creative client edits do not leave Gateway's shadow stale indefinitely.
- Placements fail closed while the controlling Paper inventory is still
  initializing, instead of falling back to an old Gateway inventory.
- Right-clicking an interactable while sneaking skips its normal use/open
  branch and enters block placement (the expected Minecraft behavior).
- Cross-shard placements whose block owner differs from the active Paper
  player's shard fail closed until a proper cross-shard inventory transaction
  exists, rather than consuming/placing from the wrong copy.

Other non-placement actions and legacy deployments still use the existing
mutation path. Through-portal placement retains its existing separate
handoff logic and is not included in this guarantee.

## Focused live validation

1. Enter Creative, select sand in hotbar slot 1, place it on ordinary ground.
2. Remove the sand from that exact slot. Wait for Paper inventory sync, then
   click the same ground: **no sand may be placed**.
3. Put a different block in slot 1: the Paper-held replacement, not the
   previously held sand, should be placed.
4. Switch to Survival: a successful placement must reduce the real Paper stack
   exactly once; a rejected placement must not consume anything.
5. Crouch and place against a chest, door, trapdoor, lever and button. Normal
   unsneaked clicks should still open/toggle the interactable.
6. Test Main hand, Off hand and rapid hotbar switches.
7. Reconnect on the **same shard** and repeat. Test the border next, after
   ordinary local placement is verified.
8. Check Gateway and Paper logs for TCP mutation failures, refused inventory
   authority, and dropped/late creative inventory packet relays.

## Remaining risk to evaluate

Creative inventory changes and custom block mutations still travel on
*different* TCP connections (private backend Minecraft socket vs mesh control
socket). Under extremely rapid changes, the Paper packet may not have been
processed at the moment the control mutation reaches Paper. The authoritative
inventory check prevents using Gateway's stale shadow, but it does not by
itself provide a cross-connection ordering guarantee. Before production,
evaluate forwarding the vanilla use-item-on packet over the **same** backend
Minecraft session for the active local shard, or implement an explicit
acknowledged ordering barrier. Do not claim that race is fixed based solely
on unit tests.

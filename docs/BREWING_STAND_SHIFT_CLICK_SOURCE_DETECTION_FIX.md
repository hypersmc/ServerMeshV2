# Brewing Stand Shift-Click Source Detection Fix

## Problem

After the broad persistent-container deterministic shift-click pass, brewing stands could eat items when shift-clicking. The handler treated any `InventoryPreClickEvent` whose `event.getInventory()` was the open gateway inventory and whose slot number fell inside the top window size as a top-container click.

On Minestom inventory events, player-inventory shift-clicks can still be reported with the open window as the event inventory. For small windows such as brewing stands, a player hotbar/main-inventory slot number can overlap the top container slot range. That made ServerMesh mutate the wrong source slot before the Paper-authoritative sync.

## Fix

Top-container shift-click detection now requires all of these to be true:

- the event inventory is the gateway container inventory
- the clicked slot is inside the Paper storage slot count
- the item in the top container slot matches the clicked item shell

If the shell does not match, the handler treats the click as a player-inventory shift-click and resolves the real player slot through the existing proof path.

This restores the safer behavior used by the earlier special-container handler while keeping the broader deterministic container pass for the other GUI blocks.

## Expected behavior

Brewing stand shift-clicks should no longer remove/move an unrelated brewing slot when the player actually shift-clicked from their own inventory. Paper remains authoritative for the final brewing stand contents.

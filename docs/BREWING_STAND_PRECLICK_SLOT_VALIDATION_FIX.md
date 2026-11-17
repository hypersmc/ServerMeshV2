# Brewing Stand Pre-Click Slot Validation Fix

## Problem

After the broad persistent-container deterministic shift-click pass, brewing stands could still let manual clicks mutate the fake gateway GUI before Paper validated the slot state.

That meant invalid local writes, such as placing a normal item into a bottle/ingredient/fuel slot, could briefly apply in Minestom and then be rejected by the Paper-authoritative snapshot. From the player's point of view this could look like the brewing stand ate the item.

The existing `BrewingStandRules` validation was still present, but it was mostly used by shift-click routing and was not enforced early enough for normal cursor clicks into the brewing stand slots.

## Fix

`BlockInteractionRouter` now performs a brewing-stand-specific pre-click validation before the generic container mutation path:

- slots `0..2` accept only potion/splash/lingering potion items and glass bottles
- slot `3` accepts brewing ingredients
- slot `4` accepts blaze powder fuel
- taking an item out with an empty cursor is allowed
- invalid cursor placement is cancelled before Minestom mutates the fake GUI
- likely number-key/hotbar swaps are cancelled because the source hotbar stack is not exposed reliably enough to validate safely

Shift-click still goes through the deterministic container shift handler, which uses `BrewingStandRules.shiftDestinations(...)`.

## Authority

Paper remains authoritative for the final brewing stand contents and potion item data. The gateway validation is only an early guard to prevent invalid local GUI mutations and ghost/eaten item behavior.

# Beacon Payment Item Validation Fix

## Problem
Beacon payment handling was still too permissive at the gateway menu boundary. The
Paper confirm path checked for valid payment materials, but the gateway could still
let arbitrary items enter the beacon payment slot through the local Minestom menu.
That made the beacon look like it accepted any item before the Paper-authoritative
confirm state was applied.

Vanilla beacon payment items are limited to:

- `minecraft:iron_ingot`
- `minecraft:gold_ingot`
- `minecraft:diamond`
- `minecraft:emerald`
- `minecraft:netherite_ingot`

## Fix
The gateway now validates the beacon payment slot before local menu mutation:

- Direct top-slot insert/swap into the beacon payment slot is cancelled unless the
  cursor item is one of the vanilla payment items.
- Shift-clicking a non-payment item while a beacon is open is cancelled so it
  cannot route into the beacon payment slot.
- Paper-side beacon confirm now distinguishes missing payment from invalid payment
  in the rejection message.

This keeps the slot behavior aligned with vanilla and prevents arbitrary items
from participating in the beacon confirm path.

## Notes
This does not yet solve the deeper beacon effect persistence issue. It only closes
one confirmed gap: invalid payment items must not be accepted locally or consumed
by a confirm action.

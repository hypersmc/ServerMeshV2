# Beacon / Enchanting / Anvil Creative-State and Preview Fix

## Context

The previous menu-state pass made enchanting actions fire, and anvil valid merges/renames started working. Follow-up manual testing showed three remaining issues:

- The gateway player currently runs in creative mode, but Paper-side enchanting still rejected button clicks with `not enough lapis lazuli`.
- Invalid enchanted-book anvil combinations were rejected only after clicking the stale result preview, not immediately during preview.
- Beacon payment could be consumed while the GUI selection still appeared to reset.

These are all symptoms of special menus needing a small amount of gateway menu context in addition to slot contents.

## Changes

### Enchanting table

The gateway now sends advisory player mode information in `WorkstationActionRequest.actionData`:

- `gateway_gamemode`
- `gateway_creative`

The Paper adapter uses this only for enchanting cost checks. In creative gateway mode, the enchant action no longer fails with `not enough lapis lazuli` and does not decrement lapis. Survival/non-creative behavior still requires and consumes lapis.

This is temporary until player XP/level/game-mode state is fully Paper-backed.

### Anvil

When an anvil-family menu input changes, the gateway now clears the result slot immediately before asking Paper for a new authoritative preview. This prevents Minestom/local stale result previews from staying visible for incompatible enchanted books.

Paper still performs the actual compatibility checks with Bukkit/Paper enchantment rules.

### Beacon

The gateway now echoes the selected beacon effects into the open `GatewayBeaconInventory` immediately when the client sends the beacon effect packet. Paper still validates tier/payment/effect selection and consumes the payment.

Paper's beacon response also keeps the committed GUI state anchored to the validated requested effects after a successful `beacon.update(true, true)`, avoiding a reset caused by block-state re-read timing.

## Known remaining limitation

Beacon player effects are still best-effort on the gateway player until player state/effects are fully Paper-backed.

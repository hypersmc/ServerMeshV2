# Beacon Property Overwrite Deep Fix

The beacon menu kept consuming payment while the visible selected effect did not stick. The repeated failures pointed away from generic workstation packet capture and toward beacon-specific GUI state publication.

## Problem

`GatewayBeaconInventory.applyBeaconState(...)` used the typed Minestom beacon menu methods and then always sent raw beacon window properties afterward. If the typed methods had already translated the selected effect into the Minestom/protocol id expected by the current runtime, the raw fallback values could immediately overwrite that state with the older hard-coded ids or with `0` for empty secondary effect.

That meant the Paper action could succeed and consume the payment while the client-side beacon menu still looked unchanged or reset.

## Changes

- `GatewayBeaconInventory` now uses typed Minestom beacon setters as the primary path.
- Raw beacon window properties are only sent if the typed path throws.
- Empty beacon effects now fall back to `-1`, not `0`.
- Raw fallback ids try to reflect the Minestom `PotionEffect` id/protocol id before using the legacy hard-coded id.
- Paper adapter now keeps a small per-block beacon selection cache after a successful beacon commit. This anchors the next beacon GUI snapshot to the committed selection even if Bukkit's block-state re-read lags or reports null effects immediately after `Beacon#update(...)`.

## Scope

This is intentionally limited to beacon GUI/state publication. Enchanting and anvil behavior from the previous pass was left unchanged.

Actual cross-shard player potion-effect authority is still future player-state work.

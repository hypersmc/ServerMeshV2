# Vanilla interaction fixes 3

This build changes complex block placement and interaction handling after testing showed doors could still flicker and render as partial one-block structures.

## Changes

- The gateway no longer performs optimistic client-side placement for multi-block/state-heavy blocks such as doors.
  - Paper now authoritatively builds the full block structure.
  - The adapter streams back all affected block-state deltas.
- The gateway's block interaction dedupe window defaults to 1200 ms.
- The Paper adapter now has its own idempotency guard for simple right-click interactions.
  - This catches duplicate main/off-hand or lower/upper-half door requests even if they bypass the gateway-side dedupe.
- Door interactions are canonicalized to the lower half inside the Paper adapter before toggling.

## Why

The previous build still had two visible problems:

1. Right-clicking doors/levers could toggle multiple times from one physical click.
2. Door placement could fight the gateway's optimistic lower/default block with Paper's real two-block door state, causing top-only/bottom-only or facing-specific breakage.

The new rule is: complex blocks are not predicted by the gateway. Paper is the authority and sends the final block states back.

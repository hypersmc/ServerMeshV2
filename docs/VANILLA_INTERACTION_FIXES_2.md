# Vanilla interaction fixes 2

This patch targets the remaining door/interactable issues found after `ServerMeshV2-vanilla-interaction-fixes`.

## Gateway changes

- Block-use dedupe window increased from 250ms to 900ms.
- Off-hand use packets for simple interactable blocks are acknowledged but no longer routed to the shard.
- Door clicks are canonicalized to the lower half before dedupe/routing, so clicking top and bottom halves cannot toggle twice.

## Paper adapter changes

- Door placement applies lower and upper halves without physics while both halves are being constructed.
- Door placement publishes upper half first, then lower half, so the final visible client state cannot get stuck as a top-only door after stale prediction.
- Simple openable/powerable interactions now set block data without physics and publish explicit final block-state deltas.
- Door/place and door/interact no longer schedule a broad physics resync, which could send stale transient states back to the gateway.

## Test focus

- Place doors facing north, south, east, and west.
- Right-click doors, trapdoors, fence gates, levers, and buttons once; they should only change once.
- Check that no top-only or bottom-only door remains after placement.

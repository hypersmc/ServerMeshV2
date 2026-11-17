# Beacon NMS Persistence Compile Hotfix

## Problem

`ServerMeshV2-beacon-nms-tile-persistence-failclosed.zip` referenced
`writeBeaconSelectionData(Block, PotionEffectType, PotionEffectType)` from
`ServerMeshPaperAdapterPlugin`, but the helper was missing from the class.

This caused Maven compile errors at the two beacon persistence call sites.

## Fix

Added the missing helper and a small command dispatcher:

- Writes `primary_effect:"minecraft:<effect>"` with `/data merge block`.
- Writes `secondary_effect:"minecraft:<effect>"` when selected.
- Removes `secondary_effect` when no secondary is selected.
- Attempts raw coordinate command first, then dimension-scoped command, then world-key scoped command.
- Logs command dispatch failures instead of hiding them.

The NMS tile write remains the authoritative success path; this helper is still a secondary side-effect/fallback path.

## Scope

Beacon-only compile hotfix. No enchanting, anvil, loom, stonecutter, or other workstation behavior was changed.

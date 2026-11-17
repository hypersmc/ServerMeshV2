# Brewing stand authoritative item-state rework

The video showed that brewing stand handling was still too generic:

- the brew display could appear settled/instant instead of starting from Paper's real processor state;
- water bottles could degrade visually into uncraftable potions;
- potion state was scattered through `BlockInteractionRouter` and Paper adapter helper methods.

This pass treats brewing as a special processor container instead of a plain storage window.

## Main fixes

### Potion state is now protocol-owned

Added `PotionItemData` in `servermesh-common` as the shared protocol helper for structured item data such as:

```text
potion=minecraft:water
potion=minecraft:awkward
```

The material key alone is not enough for potions. `minecraft:potion` without potion contents is an uncraftable potion, not a water bottle.

### Gateway potion bridge

Added `GatewayPotionItemBridge` in `servermesh-gateway`.

It is now the only gateway-side class responsible for:

- reading Minestom potion components when possible;
- preserving Paper-authored potion metadata from the last authoritative snapshot;
- defaulting a plain potion in brewing bottle slots to water;
- applying `POTION_CONTENTS` back to Minestom item stacks for rendering.

The old potion reflection helpers were removed from `BlockInteractionRouter`.

### Paper potion handling made direct and explicit

The Paper adapter now uses `PotionMeta` / `PotionType` directly for 1.21.7-style potion metadata and falls back only where needed.

This avoids treating potion metadata as a best-effort reflection side path.

### Brewing processor state is no longer always restored

For brewing stands, inventory replacement is still applied slot-by-slot, not via `clear()`.

However, the adapter now only restores brewing countdown/fuel state when a brew was already active before the gateway transaction. When a transaction newly completes a valid brewing recipe, Paper must be allowed to start the brew on its own tick.

After a brewing stand inventory update, the Paper adapter schedules immediate and delayed block-entity refreshes so the gateway gets the real post-tick processor state instead of holding a stale zero/settled state.

## Intended behavior

- Water bottles should stay water bottles when placed through the gateway.
- Nether wart + water bottles should progress visually instead of appearing as an instant finished/uncraftable state.
- Final potion results should come from Paper, not gateway-side recipe guessing.
- Existing shift-click/container transaction behavior should stay intact.

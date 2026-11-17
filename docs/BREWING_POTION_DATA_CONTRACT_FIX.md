# Brewing Potion Data Contract Fix

Brewing stand bottle slots cannot be represented by material key alone.
`minecraft:potion` without a potion-content payload is rendered by the client as an
uncraftable potion, so the gateway/Paper bridge now treats potion contents as part
of the ServerMesh item contract.

## Root issue

The previous patch added `itemData=potion=minecraft:water`, but the bridge still
allowed two unsafe paths:

1. Gateway rendering used reflection to apply Minestom potion components. If that
   failed, the client still saw a bare `minecraft:potion`.
2. Paper snapshots could return `minecraft:uncraftable` from a default/empty
   `PotionMeta`, and the gateway would faithfully preserve that bad state.

That made bottles visually become uncraftable even though the brewing stand was
otherwise trying to process.

## New behavior

- `PotionItemData` now has a shared `isUncraftablePotion(...)` helper.
- Gateway potion rendering uses direct Minestom APIs:
  - `DataComponents.POTION_CONTENTS`
  - `PotionContents`
  - `PotionType.fromKey(...)`
- Brewing stand bottle slots normalize plain/uncraftable potion state to
  `potion=minecraft:water` at both directions of the contract:
  - Paper snapshot -> gateway render
  - gateway update -> Paper inventory application
- The gateway no longer intentionally sends `minecraft:uncraftable` for brewing
  bottle slots.

## Important design point

This does not fake brewing recipes in the gateway. Paper remains authoritative
for recipe processing and final potion results. The gateway only preserves and
renders the item metadata that tells the client whether a `minecraft:potion` is
water, awkward, or another real potion type.

## Paper API compatibility

The Paper adapter now resolves potion types through multiple paths:

1. `PotionType.valueOf(...)` for enum-style APIs.
2. `Registry.POTION` via reflection for registry-style Bukkit/Paper APIs.
3. `PotionType.getByKey(...)` via reflection for older APIs.

This avoids silently failing to apply `potion=minecraft:water` when a Paper build
changes how potion types are exposed.

# Brewing Stand Potion State Fix

This pass fixes the brewing stand path that could make potion bottles appear as
`Uncraftable Potion` and make brewing look like it completed instantly.

## Root cause

The gateway was only moving item material keys plus opaque Paper `itemStackData`.
That works when an item originated from a Paper snapshot, but a potion bottle that
comes from the gateway/player inventory can be represented as only
`minecraft:potion` with no potion contents component.

For modern Minecraft, the potion type is not the material. It is item component
state. A bare `minecraft:potion` without potion contents is rendered/handled like
an uncraftable potion. When that bare stack was written into Paper's brewing
stand, Paper was not receiving a water bottle.

## New rule

Block entity item snapshots now include a small ServerMesh-owned `itemData` field
for structured item state that the gateway must understand. The first supported
entry is:

```text
potion=minecraft:water
potion=minecraft:awkward
potion=minecraft:swiftness
...
```

The opaque Paper `itemStackData` is still kept for full Paper round-tripping, but
`itemData` gives the gateway enough information to render and route potion items
correctly.

## Gateway behavior

- When rendering container snapshots, potion `itemData` is applied to the Minestom
  item using the Minestom data-component API when available.
- When a gateway-originated potion stack has no potion component, it is treated as
  `minecraft:water` for brewing stand bottle slots instead of allowing a bare
  uncraftable potion to be written to Paper.
- Existing Paper-authored potion data continues to round-trip when present.

## Paper behavior

- Paper snapshots now export potion contents into `itemData`.
- Paper update decoding applies `itemData` back to Bukkit potion metadata.
- Brewing stand bottle slots default bare potion stacks to water bottles, because
  vanilla brewing starts from water bottles unless a more specific potion state is
  provided.

## Why this is not another half patch

The fix does not special-case nether wart or fake an awkward potion result in the
gateway. Paper remains authoritative for the actual recipe and result. The gateway
only carries the missing item state that was needed for Paper and the client to
agree on what kind of potion is in the slot.

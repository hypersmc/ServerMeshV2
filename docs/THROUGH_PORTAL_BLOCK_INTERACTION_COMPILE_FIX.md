# Through-Portal Block Interaction Compile Fix

Fixes a gateway compile error introduced by the through-portal block interaction foundation.

## Problem

`BlockInteractionRouter` used `net.minestom.server.instance.block.BlockFace.UP` as a fallback/default face. Minestom's gateway `BlockFace` enum does not expose `UP`; vertical faces are named differently from Bukkit/Paper's `BlockFace`.

The reported compile error was:

```text
cannot find symbol
  symbol:   variable UP
  location: class net.minestom.server.instance.block.BlockFace
```

## Fix

`BlockInteractionRouter#blockFaceFromName(...)` now translates Bukkit/Paper-style vertical face names only for local Minestom placement math:

- `UP` -> `TOP`
- `DOWN` -> `BOTTOM`

The original request/mutation face string is still preserved as `UP`/`DOWN` when routed to the Paper adapter, because Paper uses Bukkit `BlockFace.UP` and `BlockFace.DOWN`.

## Scope

This is a compile fix only. It does not change the through-portal interaction contract, portal transfer behavior, preview particles, or shard config.

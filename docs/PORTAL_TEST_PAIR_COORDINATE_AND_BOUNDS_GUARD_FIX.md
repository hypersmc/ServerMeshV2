# Portal test-pair coordinate and bounds guard fix

## Problem

Running the same local `/servermeshpaper testportal x y z` command in both the Overworld and Nether creates two portals at identical local coordinates. Those are not a reversible Nether pair because vanilla/ServerMesh portal routing maps X/Z at 8:1.

Example of the broken shape:

- Overworld portal at `12, 10`
- Nether portal at `12, 10`

The Overworld portal naturally targets approximately `1, 1` in the Nether, while the Nether portal naturally targets approximately `96, 80` in the Overworld. Portal search can then select or generate different nearby portals in each direction.

The same test also becomes incomplete when the Paper adapter's configured bounds reject chunks around the portal, such as a full-Nether gateway route paired with a Paper adapter that still has `minX: 0`.

## Fix

`/servermeshpaper testportal` now supports a paired-coordinate mode:

```text
/servermeshpaper testportal pair <overworldX> <y> <overworldZ> [axis=x|z]
/servermeshpaper testportal clear pair <overworldX> <y> <overworldZ> [axis=x|z]
```

The entered coordinates are always canonical Overworld coordinates:

- on an Overworld Paper adapter, the portal is created at those X/Z coordinates;
- on a Nether Paper adapter, X/Z are divided by 8 using `PortalCoordinateMapper`.

Running the exact same pair command on both Paper servers therefore creates linked test portals. For example:

```text
/servermeshpaper testportal pair 32 74 16 axis=x
```

creates:

- Overworld local origin: `32 74 16`
- Nether local origin: `4 74 2`

The command reports the local origin, canonical origin, and exact command to run on the other dimension.

## Bounds warning

After creating or clearing a test portal, the command checks whether the Paper adapter owns the normal eight-chunk streaming neighborhood around it. If not, it prints a direct warning with the first rejected chunk and the configured bounds.

For a full Nether test layer, the Paper adapter should use:

```yaml
bounds:
  minX: -30000000
  maxX: 30000000
  minZ: -30000000
  maxZ: 30000000
```

This warning does not silently override intentional shard boundaries.

## Compatibility

The original local-coordinate command remains available:

```text
/servermeshpaper testportal <localX> <y> <localZ> [axis=x|z]
```

It now prints the matching coordinate in the other dimension and recommends pair mode for repeatable linked tests.

## Stale preview-transfer cache guard

Before a physical transfer reuses a preview-time `/portal/resolve` result, the gateway now verifies that every block in the Paper-reported target portal aperture is still `minecraft:nether_portal` in the warmed target instance.

If the portal was broken or rebuilt while the short-lived preview hint was active, the hint is discarded and the gateway performs a fresh direct resolve. The rendered preview itself is not cleared.

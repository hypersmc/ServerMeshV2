# Portal through-block interaction foundation

This build adds the first through-portal interaction layer for blocks that are already visible in a per-player portal preview.

## What it does

While `PortalPreviewManager` renders fake target-side blocks through a portal, it now also keeps a short-lived per-player mapping:

`source preview block position -> target dimension/shard/block position`

`BlockInteractionRouter` consumes that mapping when the player clicks, places, or digs a preview block. The gateway then routes the action to the real target Paper shard instead of mutating the source world.

Implemented first-pass actions:

- Right-click Paper-backed containers through the portal, such as chests/barrels/furnaces/ender chests.
- Right-click workstation blocks through the portal using the existing Paper-backed workstation path.
- Right-click simple interactables through the portal, such as doors, trapdoors, fence gates, buttons, and levers.
- Place a block against a visible preview block; the target Paper shard remains authoritative.
- Break a visible preview block in creative or survival/adventure; the target Paper shard remains authoritative.

## Important constraints

- This only works for blocks that were actually rendered by the active preview mapping.
- The source world is not mutated for through-portal actions.
- Placement and break are intentionally non-optimistic locally. The preview is refreshed after Paper accepts.
- Entity/mob attacks are not included yet. That needs projected/fake portal entity IDs mapped back to real target-side entities.
- Projectiles are not included yet. That should be a later portal entity/projectile crossing phase.

## Config

```json
"portalThroughBlockInteractionEnabled": true,
"portalThroughBlockInteractionTtlMillis": 10000,
"portalThroughBlockInteractionRefreshAfterMutation": true,
"portalThroughBlockInteractionDebug": false
```

## Suggested tests

1. Put a chest on the target side, look at it through the portal, and right-click it without crossing.
2. Place a block onto a visible target wall through the portal.
3. Break a visible target block through the portal in creative.
4. Test survival break timing on a simple block.
5. Test a door/button/lever through the portal and verify Paper state updates and the preview refreshes.

# Item entity vanilla-feel drop fix

Build: `ServerMeshV2-item-entity-vanilla-drop-fix`

This pass keeps the dropped item rendering from `ServerMeshV2-item-entity-streaming`, but fixes the first-pass gateway drop path that felt wrong in-game.

## Problem

The initial gateway drop bridge created a Paper item entity at roughly the player's body position with no authoritative velocity in the mesh protocol. Paper could spawn/render the item, but the gateway/client saw a very weak motion path: the item only moved a tiny distance and always felt like it came from the same direction.

## Changes

### Entity velocity is now part of the mesh entity snapshot

`MeshEntitySnapshot` now carries:

- `velocityX`
- `velocityY`
- `velocityZ`

Paper includes Bukkit entity velocity in snapshots/deltas. The gateway applies velocity to streamed item/falling-block entities, and entity handoff preserves the velocity fields.

### Gateway Q/drop now uses vanilla-like throw motion

For main-hand drop packets, the gateway now computes:

- spawn position slightly in front of the player's view
- spawn height near eye/hand level rather than body/feet level
- forward velocity from yaw/pitch
- upward velocity bias
- small random spread so repeated drops do not all follow exactly the same path

The imported Paper item receives this velocity with `Item#setVelocity(...)`, so Paper remains the authority for the item physics.

### Item entities use client-side gravity again

Gateway-rendered item/falling-block entities are no longer forced into no-gravity mode. Paper still sends authoritative positions, but the client can now visually interpolate the item arc more naturally between snapshots/deltas.

### Pickup safety

The gateway now checks for local inventory space before asking Paper to remove the authoritative item. This avoids deleting a Paper item if the gateway player inventory has no room for the full stack.

## Still intentionally limited

This is still not a full Paper-authoritative player inventory implementation. Remaining future work:

- preserve full item components/NBT/display metadata through Minestom rendering
- support partial pickup/split pickup when only part of a stack fits
- route GUI/cursor outside-window drops as real Paper item entities
- add proper survival-mode block-break loot/tool behavior once gateway player game mode and Paper player inventory authority are more complete

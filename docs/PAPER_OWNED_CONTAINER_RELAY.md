# Paper-owned GUI and container relay

Version: `0.2.3`

## Goal

The public Minecraft client remains connected only to the Minestom gateway, while a verified
private backend connection represents the same player as a genuine Paper `CraftPlayer`. When
Paper or an external plugin opens a standard inventory screen on that backend player, the screen
must appear and behave normally on the public client without duplicating Paper's inventory logic
inside the gateway.

## Authority model

```text
External Paper plugin / vanilla menu
            |
            | opens or mutates a real Paper container
            v
Paper backend CraftPlayer
            |
            | clientbound inventory packets
            v
ServerMesh private backend session
            |
            | lossless 1.21.7 packet-model conversion
            v
public Minestom player connection
            |
            | click / close / button / recipe / rename packets
            v
active Paper backend session
```

Paper owns:

- container/window ID;
- menu type and title;
- state/revision ID;
- all slots and the cursor item;
- data-component patches on every item;
- property values such as anvil cost, furnace progress, beacon selection, and enchantment data;
- changed-slot hashes sent by the client;
- click validation and Bukkit/Paper inventory events;
- the final authoritative inventory result.

The gateway only transports the screen protocol and blocks Minestom's local inventory handler
from independently processing packets that belong to the Paper-owned window. Stale or mismatched
container packets are consumed rather than falling through to a shadow Minestom inventory.

## Relayed Paper-to-frontend packets

- open screen;
- complete container contents;
- individual container slot updates;
- dedicated player-inventory slot updates while a Paper menu is active;
- cursor item updates;
- container property updates;
- server-initiated container close.

## Relayed frontend-to-Paper packets

- normal clicks;
- shift-click / quick move;
- hotbar swaps;
- throw/drop clicks;
- drag/quick-craft actions;
- double-click collection;
- menu button actions used by beacon, enchanting, loom, stonecutter, and similar screens;
- recipe placement requests used by crafting screens;
- anvil rename input;
- client-initiated close.

The modern click packet includes hashed changed slots and a hashed carried item. Those structures
are not rebuilt semantically. ServerMesh serializes the exact Minestom packet payload and lets the
pinned MCProtocolLib `1.21.7-1` decoder construct Paper's serverbound packet model. The reverse
path uses MCProtocolLib serialization and Minestom's pinned packet decoder. This keeps the two
libraries' item data-component models out of ServerMesh's authority code.

## Handoff and disconnect behaviour

A Paper-owned menu cannot survive a shard authority change because the menu object belongs to the
source Paper process. Before committing a prepared handoff, the gateway:

1. sends a close packet to the public client;
2. sends a matching close packet to the old backend player so Paper fires normal close handling;
3. clears the source session's container ownership;
4. promotes the prepared target session;
5. closes the old backend connection after the authority commit.

The same close path runs when the backend session fails or the frontend player disconnects.
A client-initiated close retains ownership for a short 250 ms settle window so final Paper
player-inventory/cursor corrections can still reach the public client. A generation guard prevents
a delayed settle task from clearing a newly opened Paper menu.

The default can be overridden without changing existing configurations:

```json
"backendPlayerContainerCloseSettleMillis": 250
```

## Runtime tests

Start with EssentialsX on the active Paper shard:

```text
/workbench
/enderchest
/anvil
```

Verify:

1. Each screen opens on the public client.
2. Items display with names, lore, enchantments, durability, and custom data intact.
3. Normal clicks, shift-clicks, hotbar swaps, dragging, and closing work.
4. Crafting in `/workbench` produces a Paper-authoritative result.
5. `/enderchest` changes remain visible after close and reopen on the same shard.
6. `/anvil` accepts rename input, updates cost/result, and allows taking the output.
7. Paper inventory events fire once and can cancel or modify the operation.
8. A chest-style external GUI plugin opens and receives its click callbacks.
9. Crossing a shard border with a GUI open closes it cleanly before the prepared handoff commits.
10. No duplicate local Minestom inventory click is applied.

Useful gateway logs:

```text
[gateway] Paper-owned container opened ...
[gateway] Paper-owned container ownership cleared ...
[gateway] Paper-owned container closed ...
```

## Deliberate limitations

This milestone does not claim:

- merchant offer list/select-trade transport (selection packets are safely blocked while a Paper menu owns the client);
- editable/signable book protocol;
- horse inventory special-open protocol;
- creative inventory authority outside an open Paper-owned menu;
- complete Paper ownership of the ordinary player inventory while no menu is open;
- menu migration between Paper processes;
- persistence conflict resolution for simultaneous active and standby player data.

Those belong to the player-inventory and persistence milestones after this container relay is
runtime-proven.

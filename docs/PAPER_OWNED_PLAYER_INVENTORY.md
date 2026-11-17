# Paper-owned player inventory

Version: `0.2.4`

## Goal

The active real Paper `CraftPlayer` is now the authority for the ordinary player inventory even
when no external menu is open. The Minestom player keeps only a synchronized shadow needed by the
public connection and existing gateway code; frontend inventory actions are not processed by
Minestom a second time.

Paper owns:

- hotbar slots 0-8;
- main inventory slots 9-35;
- boots, leggings, chestplate, and helmet;
- offhand;
- selected hotbar slot;
- cursor item;
- Paper/plugin-originated durability changes, enchantments, names, lore, custom model data, and Bukkit/Paper item metadata;
- click validation and Bukkit/Paper inventory events;
- plugin and command inventory mutations.

## Live packet path

```text
public Minecraft client
        |
        | window-0 clicks, selected-slot changes, creative slot actions
        v
ServerMesh gateway
        |
        | active private backend Minecraft session only
        v
real Paper CraftPlayer
        |
        | full contents, slot/cursor/held-slot corrections
        v
public client + synchronized Minestom shadow inventory
```

The packet conversion continues to use the pinned Minestom and MCProtocolLib 1.21.7 serializers.
This preserves modern item component patches and changed-slot hashes without reconstructing them
in ServerMesh.

## Prepared handoff transfer

A standby Paper player is initially seeded with the latest exported inventory from the source
Paper player. Immediately before activation, the gateway performs a second final export:

1. close any source Paper-owned menu;
2. ask Paper to resolve the open inventory/cursor transaction on its main thread;
3. export all 41 persistent player slots, cursor item, and selected hotbar slot;
4. apply that snapshot to the prepared target CraftPlayer;
5. activate the target authority session;
6. resend the complete target inventory after the gateway commits its active-session pointer;
7. retire the source backend player.

The snapshot contains both a ServerMesh-readable item description and Paper's serialized Bukkit
`ItemStack` payload. Paper-to-Paper handoff therefore retains metadata that the gateway does not
understand itself.

## Slot mapping

The transfer DTO uses vanilla player-inventory slots:

```text
0-8   hotbar
9-35  main inventory
36    boots
37    leggings
38    chestplate
39    helmet
40    offhand
```

Crafting-grid slots are temporary window state and are not persisted in the cross-shard snapshot.

## Safety rules

- Only the currently controlling backend session may relay or mutate the public inventory.
- Standby sessions cannot be used as inventory export/persistence owners.
- Window-0 clicks are consumed by the gateway and forwarded once to Paper.
- During handoff, inventory packets cannot fall through to Minestom's local click handler.
- Paper's clientbound inventory updates also refresh the Minestom shadow without sending a second
  competing correction packet.
- A final activation inventory resend prevents the target's pre-commit update from being lost.

## Runtime tests

1. Move items around with the normal player inventory open.
2. Shift-click between hotbar, main inventory, armour, and offhand.
3. Change selected hotbar slots with mouse wheel and number keys.
4. Use EssentialsX `/give`, `/clear`, `/repair`, and kit commands.
5. Use a Paper plugin or command to alter an enchanted tool and verify durability and metadata are retained.
6. Open `/workbench`, `/enderchest`, and `/anvil`, then move items between menu and player slots.
7. Cross east/west with differently named, enchanted, damaged, and custom-model items.
8. Cross while holding an item on the cursor; the source screen should close and the item should
   resolve exactly once.
9. Disconnect/reconnect and check for duplicate, missing, or reverted items.
10. Confirm Bukkit inventory events fire once on the active Paper shard.

Useful gateway logs:

```text
[gateway] Paper-owned player inventory initialized ...
[gateway] Paper-owned inventory captured ... phase=backend-open ...
[gateway] Paper-owned inventory captured ... phase=handoff-activate ...
```

## Deliberate limitations

This milestone does not yet provide crash-safe shared player-data persistence. During prepared
handoff, two real Paper players briefly exist, and each Paper process still has its own normal
player-data save lifecycle. Preventing a stale source save from overwriting a newer target state
belongs to the shared-persistence and transactional-handoff milestones.

Also deferred:

- merchant selection/offer relay;
- editable and signable books;
- horse inventory special-open protocol;
- routing every ordinary gameplay packet through Paper; gateway-semantic block placement/breaking, item drops, and food use are not yet native backend-player packets;
- complete death/respawn, effects, XP, attributes, and cooldown authority;
- cross-dimension backend handoff.

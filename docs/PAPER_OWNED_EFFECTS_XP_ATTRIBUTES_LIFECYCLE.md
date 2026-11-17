# Paper-owned effects, XP, attributes, and lifecycle

Version: `0.2.5.4`



## v0.2.5.4 same-shard bed respawn correction

The gateway-resolved bed/configured spawn is now authoritative even when it belongs to the already-active Paper shard. The first native Paper respawn teleport is acknowledged privately. The gateway then calls the authenticated `/player/backend/teleport` action, which teleports the active real CraftPlayer through Paper's API. The resulting Paper teleport is relayed to the public client and commits the final respawn position.

## v0.2.5.3 cross-shard respawn correction

Same-dimension bed/world-spawn respawn now uses the gateway's validated persisted respawn location. When that location belongs to another shard, ServerMesh prepares a genuine standby CraftPlayer there, waits for the source Paper respawn to settle, moves semantic authority without the normal border cooldown, captures final post-respawn inventory/lifecycle state, activates the target, and only then retires the source. A stale gateway `lastAlive` value no longer freezes a verified Paper-owned player after the public respawn event.

## v0.2.5.2 compile compatibility correction

The gateway no longer directly names Minestom's optional `REQUEST_GAMERULE_VALUES` action. Unsupported client-status actions use the mapper's default branch, while respawn and statistics continue to map to MCProtocolLib `RESPAWN` and `STATS`.

## v0.2.5.1 respawn bridge correction

The public Minestom client action names do not match the pinned MCProtocolLib 1.21.7-1 backend enum names. The gateway now maps `PERFORM_RESPAWN` to `RESPAWN` and `REQUEST_STATS` to `STATS` explicitly. It claims the respawn transaction before sending, consumes duplicate respawn requests, and fails closed if the authoritative Paper command cannot be sent.

## Goal

The active real Paper `CraftPlayer` is now the authority for gameplay state that previously
existed only partly in the gateway shadow player. The gateway relays live Paper protocol updates
and transfers a fresh exact state snapshot during prepared Paper-to-Paper handoff.

Paper-owned state in this milestone includes:

- experience level, progress, and total experience;
- potion/status effects, including ambient, particle, icon, amplifier, and duration state;
- attribute base values and transferable keyed plugin modifiers;
- absorption and self entity metadata;
- ordinary item cooldowns;
- fire ticks, remaining/maximum air, fall distance, portal cooldown, and no-damage ticks;
- health, food, saturation, exhaustion, game mode, flight state, and velocity;
- bed/anchor/world respawn location where both shards expose the same Paper world name;
- untyped Bukkit statistics plus live Paper statistics packets;
- alive/dead state and native Paper respawn of the real backend player.

## Live packet path

```text
active Paper CraftPlayer
        |
        | XP, effects, attributes, metadata, cooldowns, statistics
        v
private backend protocol session
        |
        | entity id remapped from private Paper player to public Minestom player
        v
one public Minecraft client
```

The conversion uses the pinned MCProtocolLib and Minestom 1.21.7 serializers. ServerMesh does not
rebuild registry-backed potion, attribute, metadata, or statistic payloads by hand.

Self-targeted packets use Paper's private backend entity id. Before decoding them into Minestom's
packet model, the bridge replaces that id with the public gateway player's entity id. This applies
to effects, attributes, and entity metadata such as absorption/air/fire presentation.

## Prepared handoff snapshot

The Paper adapter exposes the authenticated endpoint:

```text
/player/backend/state
```

Only the active non-standby session may export this state. A prepared target cannot become the
lifecycle or persistence source before authority commits.

The gateway captures state twice:

1. when opening the predicted standby Paper player;
2. immediately before activating that standby after authority changes.

The second snapshot wins. If the final request fails, the prepared snapshot is used as a bounded
fallback rather than inventing state in Minestom.

The target applies the state on Paper's main thread before it becomes the controlling backend
session. Lifecycle packets sent while the target is still standby/activating are queued by the
gateway and released only after its active-session pointer commits. This prevents the target's
pre-commit updates from being lost and prevents standby state from reaching the public client
early.

## Death and respawn

Paper's health packet still drives the public Minestom death event, so the public client receives
one ordinary death screen. The gateway suppresses its duplicate chat broadcast while Paper's
native death broadcast is being relayed.

When the user clicks Respawn:

1. the public command is processed normally by Minestom;
2. the same vanilla respawn command is sent once to the active private Paper session;
3. the old gateway semantic respawn endpoint is skipped for that verified Paper player;
4. Paper respawns the real `CraftPlayer` using its own respawn rules and plugin events;
5. Paper's position, health, XP, effects, attributes, metadata, abilities, and inventory settle the
   public player;
6. movement and Paper-owned inventory actions remain guarded during the short respawn transition.

For a same-shard respawn, the public connection initially stays at the already-loaded death position until Paper sends its authoritative teleport. For a validated bed or configured spawn on another shard, the public connection uses the gateway-resolved safe position while a prepared real Paper player is activated on that owning shard. The source Paper fallback teleport remains private and is retained only as rollback state if target preparation fails.

## Safety rules

- Standby sessions cannot export authoritative lifecycle state.
- Only the controlling session may send live lifecycle packets to the public client.
- Standby and activation packets are buffered and released after commit.
- Entity ids are remapped; Paper's private numeric player id is never sent as the public self id.
- Inventory and lifecycle snapshots are captured separately but applied in the same activation
  transaction before target control begins.
- A dead snapshot remains dead on the prepared target; it is not revived at half a heart.
- Native Paper respawn and the legacy semantic respawn path cannot execute together.
- Frontend movement is not sent back to a still-dead Paper player while respawn is settling.

## Runtime tests

1. Use `/xp add <player> 10 levels` and verify level/progress update immediately.
2. Cross the boundary and verify level, progress, and total XP remain exact.
3. Apply multiple effects with different amplifiers/durations, including an infinite effect, and
   cross repeatedly.
4. Remove an effect on Paper and verify it disappears immediately from the public client.
5. Add a plugin-defined attribute base value/modifier, cross A/B/A, and compare the Bukkit values.
6. Give absorption hearts and verify both the visible hearts and Bukkit value survive handoff.
7. Trigger an ender-pearl or plugin cooldown, cross immediately, and verify it remains enforced.
8. Cross while burning, underwater, falling, or inside portal cooldown and inspect the resulting
   Paper values.
9. Set a bed or plugin respawn location, die, click Respawn, and confirm Paper fires death/respawn
   once and places the player correctly.
10. Disconnect while alive, dead, and during respawn; confirm no real backend player remains online
    after gateway cleanup.
11. Request the statistics screen and verify Paper statistics are returned.

Useful gateway logs:

```text
[gateway] Paper-owned lifecycle captured ... phase=backend-open ...
[gateway] Paper-owned lifecycle captured ... phase=handoff-activate ...
[gateway] Paper-owned lifecycle packets activated ...
[gateway] Paper-owned respawn requested ...
[gateway] Paper-owned respawn settled ...
```

## Deliberate limitations

This is not the shared-persistence milestone. Independent Paper shard player-data files can still
save at different times, and crash-safe ownership epochs for `.dat`, advancements, complete typed
statistics, plugin persistent data, economy, and permission metadata remain v0.3.1/v0.3.2 work.

The snapshot currently transfers untyped Bukkit statistics. Live statistics packets are relayed,
but complete typed statistic and advancement persistence is not reconciled between independent
Paper directories yet.

Same-dimension respawn can now activate a prepared Paper player on the shard owning the validated bed or configured spawn. Cross-dimension Paper respawn/handoff still needs dimension-aware backend-session transfer and remains part of the later native gameplay/dimension lifecycle work.


## v0.2.5.3 cross-shard correction

A mesh-persisted bed can belong to a different Paper shard from the shard on which death occurred. The gateway now resolves that bed across the streamed mesh, prepares a real standby CraftPlayer on the owning shard, lets the source Paper respawn settle privately, then transfers the final post-respawn inventory/lifecycle state and commits authority at the bed position. Legacy gateway dead-state freezing is cleared for verified Paper lifecycle authority. Movement is held during this transaction, target preparation has an extended timeout after source settlement, and standby initialization bootstraps alive health before its spawn teleport.

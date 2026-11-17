# Player bed respawn and fall damage

This pass separates death respawn from restart-location persistence and adds basic vanilla-style fall damage routing through the Paper authority state.

## Bed respawn

Death respawn no longer uses the last saved location from `servermesh-player-locations.json`. That file still restores the player's last position on gateway restart/rejoin, but death respawn now follows player gameplay rules:

1. If the player has set a ServerMesh bed respawn point, the gateway validates the saved bed.
2. If the bed chunk is not loaded, the gateway can force-load that chunk before validation.
3. If the bed still exists and there is a safe nearby standing position, the player respawns there.
4. If the bed is missing, obstructed, or on an unavailable shard, the player respawns at configured ServerMesh spawn.

Right-clicking a bed through the gateway records a separate persisted bed respawn entry:

- `hasBedRespawn`
- `bedBlockX`
- `bedBlockY`
- `bedBlockZ`
- `bedRespawnPose`

This is intentionally separate from the normal persisted `pose`, because `pose` means "where to reconnect after a gateway restart," not "where to respawn after death."

## Fall damage

Survival/adventure players now accumulate fall distance in the gateway movement path. On landing, the gateway applies the vanilla base formula:

```text
fallDamage = ceil(fallDistance - 3)
```

The damage request is sent to the player's authoritative Paper shard using `PlayerDamageRequest` with reason `fall`. Paper still owns the health mutation and returns the authoritative player snapshot for the gateway client.

Creative and spectator players do not receive fall damage.

Fall distance resets in normal reset media/blocks such as water, lava, ladders, vines, cobwebs, scaffolding, powder snow, and berry bushes. Hay bales reduce fall damage to 20%. Slime blocks and beds cancel the fall damage in this gateway pass.

## Armor behavior

Fall damage now bypasses the current armor-reduction path in `PaperPlayerAuthorityService`, matching vanilla's core behavior that ordinary armor does not reduce fall damage. Player-vs-player damage still uses the existing armor/toughness reduction foundation.

## Config

New gateway config fields:

```json
"playerFallDamageEnabled": true,
"playerFallDamageSafeDistanceBlocks": 3.0,
"playerBedRespawnEnabled": true,
"forceLoadBedChunkForRespawn": true
```

## Known limitations

This is still a foundation pass. It does not yet model:

- Feather Falling / Protection enchantment reduction
- Jump Boost fall-distance adjustment
- crouch-sensitive slime behavior
- sleeping/time-skip behavior
- exact vanilla bed respawn search order for every edge case

Those should be added when the broader item component / potion effect / enchantment player systems are implemented.

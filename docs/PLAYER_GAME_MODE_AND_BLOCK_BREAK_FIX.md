# Player game mode and block break authority fix

This pass fixes two player-core problems discovered after the default-gamemode persistence fix.

## Game mode restore behavior

`defaultGameMode` remains the normal source of truth. A stale auto-saved `survival` value in
`servermesh-player-locations.json` should not override a gateway configured as creative.

For testing per-player modes through `servermesh-player-locations.json`, the gateway now supports
intentional player-file overrides:

- `restorePersistedPlayerGameMode: true` restores any saved `gameMode` value.
- `restorePersistedPlayerGameMode: false` keeps `defaultGameMode` authoritative, but still allows
  deliberate adventure/spectator test overrides when `allowPlayerFileGameModeOverrides: true`.
- Add `"forceGameMode": true` to a player entry to force any persisted `gameMode`, including
  `survival`, over `defaultGameMode`.

Example:

```json
{
  "players": {
    "<uuid>": {
      "username": "Tester",
      "gameMode": "spectator",
      "forceGameMode": true
    }
  }
}
```

Automatic location saves preserve `forceGameMode` once it exists on an entry.

## Block break behavior

The gateway no longer treats every dig packet as a creative instant break.

Mode behavior is now split:

- Creative: break is routed on `STARTED_DIGGING`, immediately removes the block, and tells Paper not
  to create drops.
- Survival: `STARTED_DIGGING` starts a gateway mining session. The actual break is routed only after
  `FINISHED_DIGGING` and a minimum hardness/tool-time check. Paper receives `dropItems=true`.
- Adventure: same delayed break flow as survival, but only if the held item has a matching modern
  Minestom `CAN_BREAK` / legacy-style `CAN_DESTROY` component. Otherwise the block is restored.
- Spectator: all break attempts are denied and the current block is resent.

The hardness/tool check is still a foundation pass, not full vanilla parity. It uses Minestom block
hardness when available and fallback categories otherwise. Enchantments, potion effects, underwater
mining, airborne mining, tool durability, exact harvest rules, and Paper-side player-tool context are
future combat/survival-auth phases.

## Paper mutation contract

`BlockMutationRequest` now carries `dropItems` for break operations. Paper uses:

- `dropItems=true`: `Block#breakNaturally()`
- `dropItems=false`: `Block#setType(AIR, true)`

This prevents creative breaks from dropping items while preserving normal survival/adventure drops
where Paper can produce them.

## Follow-up fixes

- `PLAYER_FILE_GAMEMODE_AND_BREAK_TIMING_FIX.md` reloads edited player persistence files before join-time reads, makes `forceGameMode: true` an absolute explicit override, and removes the strict gateway wall-clock `still mining` reject for survival/adventure finished-digging packets.

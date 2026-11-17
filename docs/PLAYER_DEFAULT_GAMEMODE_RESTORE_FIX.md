# Player Default Game Mode Restore Fix

This fix separates location persistence from game-mode restoration.

## Problem

`defaultGameMode` was only used when a player had no saved persistence entry. If `servermesh-player-locations.json` already contained the player with `gameMode: "survival"`, that persisted value overrode `defaultGameMode: "creative"` on every join.

That made the configured default feel broken after a player had ever been saved in another mode.

## Fix

Added gateway config:

```json
"restorePersistedPlayerGameMode": false
```

Default behavior is now:

- restore the saved location when `restorePersistedPlayerLocation` is true
- apply `defaultGameMode` for the live session
- keep saving game mode into the persistence file for debugging/future profile work
- only restore the saved game mode when `restorePersistedPlayerGameMode` is explicitly set to true

The gateway now avoids sending game-mode/ability updates during `AsyncPlayerConfigurationEvent`, because Minestom is still in `SERVER_CONFIGURATION` and rejects `PlayerAbilitiesPacket` in that phase. The configuration step only sets the spawn instance/respawn point. The effective initial game mode is applied during first-spawn handling and once more on the next tick after the first-spawn teleport, after the connection has entered normal play handling.

## Notes

This does not yet implement full profile/gameplay-state persistence. It intentionally keeps the current phase conservative: location persistence is active by default, while game-mode restoration is opt-in so `defaultGameMode` remains reliable during testing.

## Follow-up override behavior

A later player-mode pass added `allowPlayerFileGameModeOverrides` and optional per-player
`forceGameMode` support. With `restorePersistedPlayerGameMode: false`, stale auto-saved survival
still does not override `defaultGameMode`, but deliberate adventure/spectator entries in
`servermesh-player-locations.json` can be used for testing. Set `forceGameMode: true` on a player
entry to force any saved `gameMode`, including survival.

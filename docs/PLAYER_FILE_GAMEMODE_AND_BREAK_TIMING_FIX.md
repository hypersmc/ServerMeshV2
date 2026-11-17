# Player File Game Mode and Break Timing Fix

This pass fixes two regressions from the first game-mode/block-break implementation.

## Player-file game mode overrides

`servermesh-player-locations.json` is now reloaded when the gateway reads a player state if the file changed on disk. This makes manual edits usable without relying on stale in-memory state from gateway startup.

`forceGameMode: true` now wins even if implicit player-file game-mode overrides are disabled. This keeps the explicit testing/admin path reliable:

```json
{
  "gameMode": "survival",
  "forceGameMode": true
}
```

Supported forced values remain:

- `survival`
- `creative`
- `adventure`
- `spectator`

The default remains conservative: auto-saved stale `survival` values should not override `defaultGameMode: "creative"` unless `forceGameMode` is true or full persisted game-mode restore is enabled.

## Survival/adventure block break timing

Survival and adventure no longer break blocks on `STARTED_DIGGING`; the gateway still waits for the client's `FINISHED_DIGGING` packet.

The previous patch also did a strict wall-clock check against gateway-estimated hardness. That caused false rejects such as `still mining` for fast vanilla blocks like sand, dirt, and grass because the gateway's approximate timing did not always match the client.

The new behavior is:

- creative: break instantly on start, no drops
- survival: break only on finish, Paper performs the break with drops
- adventure: same finish flow, but only if the held item has matching CanDestroy/CanBreak data
- spectator: deny break attempts

This preserves normal hold-to-mine behavior for vanilla clients without false `still mining` rejects from approximate gateway timing.

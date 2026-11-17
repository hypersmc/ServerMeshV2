# Player Core State Foundation

This pass starts moving ServerMesh player handling away from the old demo-only model where the gateway always spawned players in creative at the configured spawn and Paper only tracked pose/health/food.

## Added protocol state

`PlayerSnapshot` and `MeshPlayerSnapshot` now carry additional gameplay state:

- max health
- saturation
- absorption
- armor points
- armor toughness
- game mode (`survival`, `creative`, `adventure`, `spectator`)
- allow-flying / flying flags
- experience level/progress

The old constructors are still present so older internal call sites can compile while the protocol is migrated.

`PlayerInputFrame` now optionally carries a full `PlayerSnapshot`. The top-level pose fields remain for compatibility, but the authority shard can now update armor/gamemode/food-style player state from the gateway without trusting the client to reset authoritative health.

## Gateway state collection

Added `GatewayPlayerSnapshots` to centralize conversion from the real Minestom player to the mesh player protocol.

It currently calculates armor/toughness from equipped armor material keys and sends those values to the authority shard. Paper-side damage now uses the vanilla-style armor reduction formula before applying damage.

Creative and spectator records are treated as damage-immune by the Paper authority service.

## Game mode support

Gateway config now has:

```json
"defaultGameMode": "creative"
```

Supported values:

- `survival`
- `creative`
- `adventure`
- `spectator`

The old behavior remains the default because the project has been tested mostly in creative. The configured default game mode is authoritative by default; persisted location files do not override it unless `restorePersistedPlayerGameMode` is explicitly enabled.

Block editing now has basic mode gates:

- survival: place/break allowed
- creative: place/break allowed
- adventure: place/break denied until CanPlaceOn/CanDestroy support is implemented
- spectator: place/break denied

Survival placement decrements the placed item from the gateway player's hand after Paper accepts the placement.

## File-backed last location persistence

Added `PlayerPersistenceStore` in the gateway.

New config fields:

```json
"playerLocationPersistenceEnabled": true,
"playerLocationPersistenceFile": "servermesh-player-locations.json",
"playerLocationSaveIntervalMillis": 5000,
"restorePersistedPlayerLocation": true,
"restorePersistedPlayerGameMode": false
```

The gateway saves each player's last known location, game mode, health, food, and authority shard to a JSON file. On first spawn after restart, the player is restored to that saved location instead of always returning to the configured spawn point. Saved game mode remains in the file for inspection/future profile work, but it is not applied unless `restorePersistedPlayerGameMode` is true. Game-mode/ability packets are intentionally not sent during Minestom player configuration; they are applied from first spawn onward so the client is no longer in `SERVER_CONFIGURATION`.

The storage is intentionally file-backed for now so it is easy to inspect and replace later with a database-backed profile service.

## Not finished yet

This is a foundation pass, not the final player implementation.

Still future work:

- full vanilla attack damage calculation from actual held weapon, enchantments, armor enchantments, effects, cooldowns, and shields
- true adventure-mode CanPlaceOn/CanDestroy item component support
- spectator-specific interaction/no-clip/view behavior beyond block edit denial
- persistent inventory/profile data if the gateway process itself should own player inventory between restarts
- database-backed player/profile storage

## Follow-up: game mode and block break authority

See `docs/PLAYER_GAME_MODE_AND_BLOCK_BREAK_FIX.md` for the follow-up pass that separates creative,
survival, adventure, and spectator block break behavior and adds intentional player-file game mode
overrides.

## Follow-up fixes

- `PLAYER_FILE_GAMEMODE_AND_BREAK_TIMING_FIX.md` reloads edited player persistence files before join-time reads, makes `forceGameMode: true` an absolute explicit override, and removes the strict gateway wall-clock `still mining` reject for survival/adventure finished-digging packets.

## Bed respawn and fall damage follow-up

See `docs/PLAYER_BED_RESPAWN_AND_FALL_DAMAGE.md` for the follow-up pass that separates death respawn from restart-location persistence and adds survival/adventure fall damage through the Paper authority health model.

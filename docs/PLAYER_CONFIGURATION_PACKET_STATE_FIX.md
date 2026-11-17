# Player Configuration Packet State Fix

## Problem

The previous default-game-mode persistence fix applied the player's effective game mode during `AsyncPlayerConfigurationEvent`.

That event runs while Minestom still treats the connection as `SERVER_CONFIGURATION`. Calling `Player#setGameMode` / `Player#setAllowFlying` can emit `PlayerAbilitiesPacket`, which is a play-state packet. Minestom rejects that packet in configuration state with:

```text
java.lang.IllegalStateException: Packet type class net.minestom.server.network.packet.server.play.PlayerAbilitiesPacket cannot be sent in state SERVER_CONFIGURATION!
```

## Fix

The gateway now keeps `AsyncPlayerConfigurationEvent` limited to configuration-safe work:

- set the spawning instance
- compute/restore the spawn position
- set the respawn point

The effective game mode is applied after first spawn, when the connection has entered normal play handling, and again on the next tick after the first-spawn teleport.

`GatewayPlayerSnapshots.applyGameMode(...)` also now guards against `IllegalStateException` from Minestom packet-state validation. This prevents an accidental early player-state sync from crashing the gateway if Minestom rejects an ability/game-mode packet before the client is fully in play state.

## Behavior preserved

`restorePersistedPlayerGameMode` remains false by default. That means the gateway still restores persisted location by default, but the configured `defaultGameMode` remains authoritative for the live session unless game-mode restoration is explicitly enabled.

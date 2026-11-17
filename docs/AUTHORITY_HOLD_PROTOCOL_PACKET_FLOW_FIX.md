# Authority hold protocol packet flow fix

Version: `0.1.4`

The authority hold no longer cancels every play packet outside a small allowlist. That broad
cancellation blocked Minestom's chunk-batch acknowledgements, initial teleport confirmation, and
player-loaded notification after first spawn. The server fired `PlayerSpawnEvent` quickly, but the
client remained on Loading Terrain until its own fallback and then rendered incomplete chunks.

The hold now uses an explicit gameplay-action denylist. Transport and protocol control packets,
movement packets, keepalives, settings, chat, commands, and unknown future packets pass through.
Movement remains pinned by the existing `PlayerMoveEvent` hold guard.

One-time diagnostics are emitted for the critical first-spawn packets:

- `hold-protocol ... packet=chunk-batch-received`
- `hold-protocol ... packet=teleport-confirmed`
- `hold-protocol ... packet=player-loaded`
- `hold-protocol ... packet=configuration-acknowledged`

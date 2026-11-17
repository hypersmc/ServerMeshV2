# Portal Through-Player Projection Fake Player Packet Fix

The previous visible-player projection test proved that the portal projection transform was correct with a zombie placeholder, but `minecraft:player` did not render when spawned as a normal Minestom entity. Vanilla clients require player-info/profile data for a player-typed entity before they will render it.

This change keeps mob/entity projection unchanged and adds a dedicated fake-player profile bridge for projected players:

- projected players still use the existing portal-local transform;
- the gateway sends a per-viewer `PlayerInfoUpdatePacket` for the projected player entity UUID before attaching the player-typed entity;
- the gateway removes the temporary profile with `PlayerInfoRemovePacket` when the projection despawns;
- packet construction is reflective so this stays tolerant of Minestom packet record shape changes across 1.21.x;
- if the packet bridge cannot be created on a local Minestom build, the code falls back to the configured visible debug proxy instead of spawning another invisible player entity.

This is still visual-only. It does not yet route attacks or interactions against projected players.

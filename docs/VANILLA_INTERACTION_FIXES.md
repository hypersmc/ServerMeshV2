# Vanilla interaction fixes

This build fixes three issues found in `ServerMeshV2-vanilla-interactions`.

## Entity delta crash fix

Paper entity deltas can arrive before the gateway has the target Minestom chunk attached. The gateway now:

- ignores Paper entity deltas when no gateway player is interested in that entity,
- loads the target gateway chunk before spawning/updating a pushed entity,
- re-attaches an entity if Minestom reports it is not attached yet,
- catches Minestom current-chunk teleport failures so the scheduler does not crash.

## Block interaction dedupe

The client can send one physical right-click as multiple block-use packets, commonly main hand plus off hand. The gateway now deduplicates right-click block interactions for a short window so doors/levers/buttons are not toggled twice.

## First multi-block placement support

The gateway now sends placement context to the node API, including clicked face and player yaw. The Paper adapter uses that for the first multi-block placement case:

- doors now place lower + upper halves,
- door placement sends live deltas for both halves,
- door interaction sends deltas for the interacted half and the other half.

This is still not full vanilla placement. Beds, tall plants, double slabs, torches, stairs/slabs orientation, waterlogging, and container interaction still need dedicated handling.

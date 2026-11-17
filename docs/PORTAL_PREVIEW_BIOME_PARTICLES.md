# Portal preview biome particles

This change adds a lightweight visual-only particle pass to the portal preview renderer.

## Goal

When a player views a target dimension through a fake ServerMesh portal preview, the gateway can now emit client-only ambient particles that match the target-side biome sampled from Paper chunk snapshots. This keeps the effect per-player and does not mutate Paper or gateway world state.

## Behavior

- Particles are emitted only while the portal preview is active.
- Emission is now movement-independent: once a valid preview frame has created a particle context, a lightweight scheduled emitter keeps spawning particles even if the player stands still and does not move their head.
- Candidate particle points are clipped through the same source portal aperture projection used by the preview, so they should appear inside the portal window instead of outside the obsidian frame.
- The target biome is sampled from the target `ChunkSnapshot.biomes()` data already carried by the portal preview fetch.
- If the target biome has no known ambient particle mapping, no particles are emitted.
- When the preview clears, the player looks/moves away, disconnects, or changes dimension, emission stops. Already-spawned client particles naturally expire on the vanilla client.

## Initial biome mappings

- `minecraft:basalt_deltas` -> `Particle.WHITE_ASH`
- `minecraft:crimson_forest` -> `Particle.CRIMSON_SPORE`
- `minecraft:warped_forest` -> `Particle.WARPED_SPORE`
- `minecraft:soul_sand_valley` -> `Particle.ASH`

## New gateway config fields

```json
"portalPreviewParticlesEnabled": true,
"portalPreviewParticleIntervalMillis": 300,
"portalPreviewParticleSamplesPerBurst": 4,
"portalPreviewParticleDepthBlocks": 10,
"portalPreviewParticleOffsetBlocks": 0.04
```

## Notes

This is intentionally not an authoritative gameplay system. It only sends `ParticlePacket`s to the viewing player. Vanilla particles that the client already spawned cannot be individually removed; ServerMesh stops new preview particle emission when the target view is no longer valid.

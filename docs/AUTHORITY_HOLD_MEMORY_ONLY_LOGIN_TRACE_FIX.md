# Authority hold memory-only login and trace fix

Version: `0.1.3`

## Problem

Players whose saved authority shard was offline still remained on the vanilla `Loading terrain` screen for about 30 seconds before entering the local holding world. When entry finally completed, the generated floor could have collision while its surface was not rendered correctly.

## Changes

- Holding instances now use Minestom `IChunkLoader.noop()` instead of the default shared `AnvilLoader("world")`.
- The complete first-spawn chunk window is generated and relit during gateway startup.
- Full PLAY-state chunk packets are serialized into Minestom's `CachedPacket` cache before any player can select the holding instance.
- Automatic chunk retrieval is disabled after startup preparation so first spawn cannot start an unexpected disk or generator load.
- The required chunk window is revalidated immediately during `AsyncPlayerConfigurationEvent`.
- Timestamped `login-stage` diagnostics identify configuration entry, hold chunk readiness, instance selection, and first spawn.
- First-spawn transitions exceeding `authorityHoldFirstSpawnWarningMillis` are marked `warning=slow-first-spawn`.

The exact protected real dimension, position, and authority shard remain unchanged by this patch.

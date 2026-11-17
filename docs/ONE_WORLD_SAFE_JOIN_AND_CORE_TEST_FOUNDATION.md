# One-world safe join and guided core test foundation

## Why this pass exists

The project is returning to the ordinary single-dimension/multi-shard gameplay milestone before
adding more portal-only features. Two gaps were addressed first:

1. A player reconnecting to a location owned by an offline/recovering shard could spawn into an
   empty gateway chunk, fall, and have the bad temporary position persisted.
2. Broad gameplay support existed, but there was no repeatable in-game validation sequence.

## Safe join behavior

When the shard owning the initial/persisted position is not `ONLINE`, the gateway now:

- keeps the player at the intended saved coordinates with gravity disabled and invulnerability on;
- pins x/y/z while still allowing camera yaw/pitch changes;
- blocks gameplay interactions while leaving chat and `/servermesh` commands available;
- does not initialize Paper authority, shadows, normal visibility, fall damage, or movement saves;
- does not overwrite the persistence file on movement or disconnect;
- waits for the owning shard to become `ONLINE`;
- fetches the authoritative center chunk directly from Paper;
- rewrites the gateway center chunk before releasing the player;
- then starts the normal authority, streaming, visibility, projection, and persistence paths.

If the saved shard remains unavailable beyond the configured timeout, the gateway can use the
configured spawn only when the shard owning that spawn is online.

### Configuration

```json
"safeJoinWhenPersistedShardUnavailable": true,
"safeJoinCheckIntervalMillis": 250,
"safeJoinChunkReadyTimeoutMillis": 5000,
"safeJoinFallbackTimeoutMillis": 30000,
"safeJoinFallbackToSpawn": true,
"safeJoinStatusIntervalMillis": 1000
```

## Gateway command

The gateway now owns a real Minestom `/servermesh` command:

```text
/servermesh status
/servermesh test start core
/servermesh test status
/servermesh test pass [note]
/servermesh test fail [note]
/servermesh test skip [note]
/servermesh test report
/servermesh test cancel
```

Alias: `/sm`.

## Guided core validation

The `core` suite contains 23 steps covering:

- movement, sprint/jump/crouch/swim;
- automatic Overworld authority handoff detection;
- survival, creative, adventure, and spectator rules;
- cross-shard chat and an explicit vanilla/Paper command-routing check;
- entities, attacks, item drops, stack merging, and falling blocks;
- stateful/multiblock blocks;
- containers and workstation sweep;
- damaged-item round-trip as an explicit known-gap check;
- health, food, ordinary damage, death, respawn, and beds;
- reconnect persistence;
- join during shard outage/recovery;
- live shard outage/recovery.

Movement, handoff, death, respawn, and reconnect are observed automatically. Reconnect only passes when the restored dimension and position remain within 1.5 blocks of the pre-disconnect pose. Visual and
vanilla-behaviour checks use explicit tester pass/fail/skip results. The current step is repeated in
the action bar and printed in chat when it begins.

## Manual tests for this build

### Safe join

1. Stand on `west`, disconnect, and confirm the persistence file contains the correct position.
2. Stop `west`.
3. Reconnect through the gateway.
4. Confirm the player stays pinned and cannot fall or interact.
5. Disconnect once while waiting and verify the persisted pose was not replaced.
6. Reconnect, start `west`, and wait for recovery.
7. Confirm the saved center chunk appears before release and the player resumes at the original pose.

### Core test command

1. Run `/servermesh test start core`.
2. Follow the action-bar/chat instructions.
3. Use pass/fail/skip with short notes.
4. Run `/servermesh test report` at any point.
5. Confirm the original game mode is restored on completion/cancel.

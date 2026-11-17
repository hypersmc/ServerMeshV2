# One-world correctness and guided-test hardening

This pass follows the first full guided one-world test run.

## Authority dimension guard

- `RegionDirectory` no longer falls back to routes from another dimension when a dimension has no configured routes. Missing dimension routes now fail closed.
- `AuthorityRouter` treats authority IDs as dimension-scoped.
- A stale authority shard belonging to another dimension is demoted where possible and rebound to the correct owner before movement is routed.
- Handoff, shadow cleanup, disconnect demotion, and recovery re-promotion no longer use cross-dimension shard-ID fallback.
- The core handoff test only passes when both the player and new authority remain in the same dimension.

## Game-mode test enforcement

The guided suite now actively applies Survival, Creative, Adventure, and Spectator to both:

1. the gateway-connected Minestom player; and
2. the Paper authority snapshot through an immediate player-state sync.

The requested mode is rechecked while the step is active. A step cannot be manually passed while the reported game mode differs from the required mode.

## Better result states

The suite now supports:

```text
/servermesh test partial [note]
```

A `pass` note that clearly describes a remaining defect, such as `passed but ...`, is automatically recorded as `PARTIAL` instead of `PASSED`.

## Reconnect validation

The reconnect checkpoint is now captured at disconnect time rather than when the instruction first appears. The report includes:

- expected disconnect dimension and position;
- actual reconnect dimension and position;
- authority shard and authority-dimension validity;
- exact persistence-file reason/source data.

Accepted movement positions are saved explicitly so temporary or stale client coordinates are not used accidentally.

## Safe-join validation

The offline-join step is now automatic. It requires:

- a safe hold to have been observed while the saved shard is unavailable;
- release after the shard is ready;
- restoration near the accepted disconnect position;
- authority belonging to the restored dimension.

Safe-join release saves the exact intended release position.

## Runtime tests

1. Run `/servermesh test start core` again.
2. Confirm the mode line changes for Survival, Creative, Adventure, and Spectator.
3. Cross only the `west`/`overworld-main-east` boundary. A Nether authority must fail rather than pass.
4. On reconnect, move to a chosen position immediately before disconnecting. The expected checkpoint should match that position.
5. For the offline-join step, reconnect before starting the saved shard and verify that the test observes both hold and release automatically.

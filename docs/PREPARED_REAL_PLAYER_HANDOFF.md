# Prepared real Paper player handoff

Version: `0.2.2`

ServerMesh v0.2.2 removes the full private-Paper login path from the normal visible
same-dimension border crossing. It does this by creating and verifying a target
CraftPlayer while the current shard is still authoritative, then committing that
already-ready session after the semantic authority handoff succeeds.

## Why this exists

Before this build, the public client stayed connected to the Minestom gateway, but a
border crossing still triggered this sequence after the player had crossed:

```text
close old Paper player
request target login ticket
complete Minecraft login/configuration
load Bukkit player data and fire join events
verify Bukkit.getPlayer(uuid)
resume real-player control
```

Paper login, plugin pre-login/join hooks, world placement, and protocol configuration
made the crossing feel delayed even though the public client never reconnected.

## Prepared path

For normal movement, the gateway now performs:

```text
frontend approaches boundary
  -> project movement ahead into the likely target route
  -> prepare semantic player import on target
  -> issue one-use standby backend login ticket
  -> create real target CraftPlayer
  -> acknowledge target login teleports privately
  -> verify Bukkit.getPlayer(uuid) and the session id

frontend crosses boundary
  -> AuthorityRouter performs its normal prepare/promote/demote transaction
  -> gateway sends final snapshot to /player/backend/activate
  -> target standby becomes active
  -> active-session pointer switches atomically
  -> old backend player is closed
  -> movement resumes after a short activation settle window
```

The old backend connection is not closed until the target is ready and activation has
succeeded. This avoids a login-sized control gap and preserves a fallback session while
the target is being prepared.

## Standby restrictions

A standby session is a genuine CraftPlayer, but ServerMesh treats it as non-authoritative:

- no frontend movement is sent to it;
- no player commands are routed through it;
- its health, game mode, abilities, velocity, chat, and teleports do not control the
  public player;
- Paper's per-tick CraftPlayer-to-semantic mirror skips it;
- it is invulnerable and non-collidable;
- its initial/configuration teleports are acknowledged only on the private connection.

After semantic authority moves, activation reapplies the final gateway snapshot and
marks the target real player as the active Paper authority mirror.

During the short overlap, the former backend session may remain connected, but it is no
longer allowed to relay state or plugin corrections after `AuthorityRouter` identifies a
different authoritative shard. This prevents the old Paper server from pulling the
public player back during the commit window.

## Prediction and cleanup

The target is selected by projecting the player's current horizontal movement direction
by `backendPlayerStandbyPreconnectDistanceBlocks` (default `18`). The route selected by
the normal most-specific ownership rule is prepared when it differs from the current
authority and supports backend sessions.

Relevant gateway defaults:

```json
{
  "backendPlayerStandbyPreconnectDistanceBlocks": 18.0,
  "backendPlayerStandbyIdleTimeoutMillis": 5000,
  "backendPlayerStandbyReleaseDistanceBlocks": 36.0,
  "backendPlayerStandbyPredictionMinMovementBlocks": 0.02,
  "backendPlayerHandoffActivationSettleMillis": 250
}
```

These values are optional. Existing `gateway.json` files use the Java defaults when the
fields are absent.

An unused standby is closed when prediction changes, the player leaves the target border
zone, the target becomes unavailable, or the idle timeout expires. The existing
`handoffCooldownMillis` authority cooldown remains responsible for preventing authority
thrash after an actual crossing.

## Reactive fallback

Prepared handoff is an optimization, not a new correctness dependency. The gateway keeps
the previous v0.2.1.1 path when:

- the player crosses faster than the standby can complete login;
- movement does not provide a predictable target;
- the target was unavailable during preconnection;
- standby preparation, login, verification, or activation fails;
- an abrupt plugin teleport crosses a shard boundary.

In that case the old backend connection remains alive while a target-authority candidate
logs in, and control switches only after the candidate verifies. The crossing can still
have a smaller delay, but it should not close the old session first.

## Runtime diagnostics

Approaching a configured Paper-to-Paper boundary should produce:

```text
[gateway] opening real backend Paper player ... shard=west standby=true ...
[gateway] prepared real backend Paper player verified ... shard=west admittedStandby=true ...
```

Crossing should then produce:

```text
[gateway] prepared real backend handoff committed ... oldShard=overworld-main-east newShard=west admittedStandby=true ...
```

`admittedStandby=false` means the reactive candidate path was used because no prepared
standby was ready.

## Current compatibility limitation

The standby is a normal online Paper player. Paper and external plugins therefore see its
join and quit lifecycle before it becomes authoritative, and `/list` on that individual
Paper shard may include it. ServerMesh hides configured join/quit chat messages and
prevents the standby from controlling gameplay, but it cannot make an ordinary
CraftPlayer invisible to every unmodified plugin.

This is acceptable for the current proof, but a production compatibility layer will need
a documented standby lifecycle or deeper Paper integration for plugins that perform
important work on every `PlayerJoinEvent`.

## In-game test

1. Install v0.2.2 on the gateway and both Paper shards and fully restart all processes.
2. Confirm both route ids are present in `backendPlayerSessionShardIds`.
3. Join through the gateway and verify `/servermeshbackend` on the current shard.
4. Walk slowly toward the `x = 0` boundary and confirm the target standby is verified
   before crossing.
5. Cross without stopping and confirm the commit log reports `admittedStandby=true`.
6. Immediately run `/servermeshbackend`, `/getpos`, and an external player-only command.
7. Cross back and repeat.
8. Hover near the boundary without crossing, then move away and confirm the unused
   standby closes instead of reconnecting continuously.
9. Stop the target Paper server while a standby exists and confirm the public player
   remains on the current authority and the standby is cleaned up.
10. Repeat the existing shard-offline/recovery and exact-position reconnect tests.

Paper-owned GUI/container relay remains a separate future milestone, now planned after
prepared handoff stabilization.

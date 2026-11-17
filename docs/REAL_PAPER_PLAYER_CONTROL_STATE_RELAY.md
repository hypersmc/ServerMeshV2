# Real Paper player control and state relay

Version: `0.2.1.1`

ServerMesh v0.2.1.1 builds on the v0.2.0 real-CraftPlayer proof. The private Paper
connection is now allowed to control selected state on the public Minestom player
instead of being used only for player-context commands.

## Scope

The gateway relays these Paper clientbound results:

- same-dimension player position/rotation teleports and corrections;
- health, food, and saturation;
- game-mode changes;
- invulnerability, allow-flight, flying, creative/instant-break, and ability speeds;
- velocity for the backend player's own entity;
- system-chat and action-bar components from v0.2.0.

The gateway also forwards frontend flight-toggle packets to the private Paper session,
allowing commands such as EssentialsX `/fly` to complete the normal client/Paper
ability handshake.

## Teleport coordination

A Paper or plugin teleport is not forwarded as a blind packet copy. The gateway:

1. Resolves Paper's absolute/relative position and rotation against the last backend pose.
2. Enables a movement barrier before touching the public player.
3. Teleports the public Minestom player and waits for that operation to complete.
4. Acknowledges Paper's teleport only after the frontend teleport has been applied.
5. Blocks stale frontend positions from crossing back to Paper.
6. Releases the barrier when the client reports a position near the Paper target.
7. Reapplies the frontend teleport up to twice, then closes the private backend session
   rather than leaving the public player permanently movement-locked.
8. Returns to the normal authority-first movement route, sending one accepted pose to
   the currently authoritative backend session and immediately reconciling a shard change.

The last step is intentionally not performed inside the barrier itself. Doing that would
send duplicate movement on same-shard teleports and could send a cross-boundary plugin
teleport to the old shard immediately before authority handoff.

## Authority-state integration

While a verified backend player is active, the Paper adapter mirrors the genuine
`CraftPlayer` into the existing semantic player-authority record every tick. The mirror
covers pose, health, maximum health, food, saturation, absorption, game mode, flight,
and experience.

The gateway's periodic semantic player-state poll skips verified backend players, and
the adapter's temporary custom natural-regeneration model skips them as well. Paper's
real player state therefore wins instead of being overwritten by the pre-v0.2.0 model.

## Intended runtime checks

With EssentialsX installed on the authoritative Paper shard:

```text
/home <same-world-home>
/heal
/feed
/gamemode creative
/gamemode survival
/fly
```

Expected behavior:

- `/home` moves the public player without disconnecting the private Paper session.
- Paper does not spam `moved wrongly` or `moved too quickly` for stale pre-teleport poses.
- `/heal` and `/feed` update the public health and food bars and remain synchronized.
- `/gamemode` updates public behavior and client state.
- `/fly` grants flight; the client's flight toggle is observed by Paper.

Useful gateway diagnostics:

```text
[gateway] Paper teleport relayed ...
[gateway] backend teleport movement barrier released ...
```

## Deliberate limitations

v0.2.1.1 does not yet provide:

- Paper-owned inventory/menu relay (`/workbench`, `/enderchest`, `/anvil`);
- frontend inventory click forwarding to Paper container state;
- Paper attribute-packet mirroring beyond the current 20-health public baseline;
- cross-dimension plugin teleports;
- seamless cross-shard backend-player handoff;
- arbitrary Paper clientbound packet forwarding;
- full gameplay action forwarding through the private backend player.

A plugin teleport that remains inside the same mesh dimension and authoritative Paper
capability is the supported v0.2.1.1 path. Cross-boundary movement still passes through the
existing authority system and should be treated as a separate handoff test.

## Subsequent milestones

v0.2.2 was re-prioritized to prepared real-player handoff after runtime testing showed
that reactive Paper login made otherwise-correct border crossings visibly laggy. See
[`PREPARED_REAL_PLAYER_HANDOFF.md`](PREPARED_REAL_PLAYER_HANDOFF.md).

Paper-owned container relay remains next after handoff stabilization: open-screen,
contents, slot updates, state/revision IDs, cursor state, clicks, and close handling. It
must not be implemented as independent Minestom menus because Paper and external plugins
must remain the authoritative menu owners.

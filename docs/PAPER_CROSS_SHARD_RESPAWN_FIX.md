# Paper cross-shard respawn and stale-death freeze correction

Version: `0.2.5.4`

## Runtime failures addressed

Two independent states were visible in the failed test:

1. Paper accepted `RESPAWN`, revived the authoritative CraftPlayer, and sent a teleport, but the gateway's older semantic `lastAlive` cache still said the player was dead. The public client had full hearts while movement remained frozen behind `ServerMesh player dead: respawn to continue`.
2. A bed on another shard could not be selected by the currently active Paper server. Both shard worlds use the Paper world name `world`, but the physical bed exists only in its owning shard's world data. The source Paper server therefore rejected that bed and selected its own world spawn.

## Corrected transaction

For verified Paper lifecycle authority:

1. The respawn command is still delivered exactly once to the active source CraftPlayer so normal Paper/Bukkit death and respawn events run.
2. The gateway resolves the persisted bed using the existing mesh-wide bed block and safe-position checks.
3. If the resolved position belongs to the source shard, Paper's teleport remains authoritative as before.
4. If it belongs to another shard, the gateway creates or reuses an admitted standby CraftPlayer on that target shard at the resolved safe position.
5. Initial inventory/lifecycle seeding is deferred for this special standby so a still-dead source snapshot cannot kill the prepared target during login.
6. The source Paper respawn is allowed to settle. Its local fallback teleport is acknowledged on the private connection but is not applied to the public player.
7. Semantic authority moves to the target without the ordinary border cooldown.
8. Final post-respawn inventory and lifecycle snapshots are exported from the source and applied during explicit target activation.
9. The target becomes controlling and the source backend player is retired.

If target preparation or activation fails, ServerMesh clears the transfer guard and returns the public player to Paper's captured source fallback position instead of leaving two lifecycle authorities or a frozen client.

## Additional hardening

- Verified Paper lifecycle sessions bypass the old semantic dead-player freeze.
- The stale dead action bar is cleared during public Paper respawn.
- Cross-shard respawn preparation cannot be removed by ordinary standby idle cleanup.
- Target activation waits for both target verification and source Paper respawn settlement.
- Reactive non-prepared authority candidates are clamped inside their target shard bounds before backend Paper login.
- Public movement is held while the bed-shard CraftPlayer is still preparing, preventing an ordinary border handoff from racing the respawn transaction.
- A settled source respawn receives an extended target-preparation window instead of being rolled back by the original same-shard five-second settle timer.
- Newly joined standby CraftPlayers receive nonzero snapshot health before their initial spawn teleport, avoiding teleport rejection when shard-local player data still records a dead player.
- A disconnected prepared respawn target rolls back immediately instead of leaving the source respawn guard set until timeout.

## Expected diagnostics

```text
[gateway] Paper-owned respawn requested ... backendCommand=RESPAWN
[gateway] Paper cross-shard respawn preparing target ...
[gateway] Paper respawn source settled for cross-shard transfer ...
[gateway] Paper cross-shard respawn committed ...
[gateway] prepared real backend handoff committed ... reason=paper-cross-shard-respawn
```

A failed target should instead produce:

```text
[gateway] Paper cross-shard respawn rolled back ... fallback=...
```


## v0.2.5.4 same-shard correction

The mesh-resolved bed/configured spawn is also enforced when it belongs to the current Paper shard. The source Paper respawn teleport is acknowledged privately, then the authoritative backend player is moved to the validated mesh target before the respawn guard is released.

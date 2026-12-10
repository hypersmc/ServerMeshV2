# 0.2.6.34 — native piston block actions and transient-state hold

Live test .33: all twelve reported cases passed, but pistons have visible disappearance during motion. Final states are correct.

The .33 source forwards native block events for note blocks only. The Paper physics stream also publishes ordinary block states during piston motion, including moving-piston placeholders without their moving block entity. Vanilla clients start their piston animation from the native block action; relaying that event and avoiding incompatible intermediate corrections is preferable to recreating piston simulation or inventing NBT.

## Changes

- Relay Paper piston and sticky piston block events and piston sounds to the controlling, verified frontend using the existing native private-session effect relay. Preserve the existing note-block and jukebox paths.
- At a non-cancelled local Paper piston event, hold the base, head, moved origins and moved destinations from the ordinary live block publisher for four Paper ticks. A newer event at the same coordinate supersedes an older hold. All unrelated positions remain unchanged.
- At release, read and publish actual Paper states with the existing version sequence; if a position is still a moving piston, retry up to four more ticks before falling back to its actual state. No world mutation or synthetic piston action.
- Native state capture uses the same publisher, so held coordinates are omitted from readback; acknowledgement logic itself is unchanged. The final live update restores authoritative state.
- Keep existing physics neighborhood scheduling, shard ownership checks and chunk invalidation. The hold is main-thread confined.

## Scope and limits

This is an experimental local animation fix, not general transient NBT support. The event follows the existing per-player Paper protocol rather than the independent mesh TCP stream; there is no cross-transport ordering guarantee. Cross-shard observers, chunk loads during movement, fast clocks, packet loss, and interactions directly with held coordinates may still show glitches. A hold delays authoritative updates for affected positions by about 200 ms at 20 TPS (longer if the server is lagging). The bounded fallback may still expose a transient placeholder if motion is unusually long. No changes to distributed redstone, entity collision, or cross-shard piston authority.

## Test

Deploy matching gateway and Paper adapter JARs. Test normal and sticky pistons in all six directions, empty and loaded, including retraction, rapid toggles, multiple pushed blocks and slime/honey. Check final block states with a second player on the same shard; repeat the .33 regression checklist. Test near the shard boundary separately. Unit tests cover hold scope and overlapping generations; visual parity requires live testing.

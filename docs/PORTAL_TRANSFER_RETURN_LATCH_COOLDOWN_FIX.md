# Portal transfer return latch/cooldown fix

This fix addresses delayed return transfers after a successful portal crossing.

## Problem

After a player transferred through a Nether portal, turning around and trying to go back could be ignored for several attempts before the return transfer finally happened. The transfer itself was fast, but the post-transfer guard behaved like a several-second lockout.

The main cause was the ordering in `PortalTransferManager.handleMove`:

1. The duplicate-transfer cooldown was checked before detecting whether the player had left portal blocks.
2. While the cooldown was active, `handleMove` returned immediately.
3. Because of that, a move outside the destination portal could not clear the exit latch until the cooldown expired.
4. The default cooldown was still `4000ms`, which made the return feel like two or three ignored attempts.

## Change

- Portal contact detection now happens before the duplicate-transfer cooldown.
- If the player is no longer in portal blocks, warmup state and the exit latch are cleared immediately, even during cooldown.
- The duplicate-transfer cooldown remains as a small same-tick / double-fire guard, but the default was reduced from `4000ms` to `250ms`.
- Debug logging was added behind `portalPreviewDebug` for:
  - exit latch cleared after leaving a portal,
  - transfer ignored while waiting for exit,
  - transfer ignored due to duplicate cooldown.

## Intended behavior

After transfer:

1. The player is latched only while still inside the destination portal blocks.
2. As soon as the gateway observes a non-portal move, the latch clears.
3. The player can intentionally turn around and re-enter the portal almost immediately.
4. The small cooldown still prevents duplicate transfers from the same crossing tick.

This keeps the anti-ping-pong protection but removes the multi-second return delay.

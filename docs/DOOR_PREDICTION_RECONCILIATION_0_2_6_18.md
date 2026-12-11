# Door client-side prediction reconciliation (ServerMesh 0.2.6.18)

## Observed issue

Sometimes a single right-click shows a door **open → close → open**,
although the Paper shard toggles the door only once. The existing
\`PaperLiveBlockBridge\` coalesces upper/lower door deltas on one Gateway
tick, but \`BlockInteractionRouter\` previously sent
\`AcknowledgeBlockChangePacket(sequence)\` **immediately**, before the
authoritative block data had reached Gateway.

Minecraft predicts door toggles locally. If the sequence is acknowledged
while Gateway/client state still represents the old closed door, that
predicted state may be rolled back before Paper's final open state arrives.
The extra transition is visual reconciliation, not necessarily duplicate
Bukkit interaction events.

## What changed

1. **Only ordinary non-sneaking door interactions defer the ACK.**
   Through-portal interactions, placements, breaks, beds and non-door
   interactables retain their existing acknowledgement logic.
2. **Paper returns both final door halves in the same mutation RPC response.**
   Each is a compact \`BlockDelta\` with actual block data and the Paper
   emission sequence. **No full chunk snapshot** is serialized or requested.
3. **Gateway validates the pair** before using it: shard ID, dimension, exact
   x/z, lower/upper y and half, matching open/closed state, and positive
   sequence numbers.
4. **Gateway installs both halves in the same Minestom world tick**, sends
   the final block packets to nearby players, and only then acknowledges
   the triggering client's prediction sequence.
5. The existing asynchronous pushed door deltas remain enabled. Gateway
   suppresses queued *older-or-equal* versions of the same door for a short
   bounded reconciliation window so an older delayed/coalesced push cannot
   overwrite the newly committed pair.
6. If the RPC times out, is rejected or doesn't return a valid door pair,
   Gateway sends its current block states for both halves and clears the
   pending client prediction, avoiding indefinitely stuck sequence IDs.
7. The response is still available if the live push socket is disconnected
   or disabled: Paper captures the final block states for the RPC even when
   it cannot push live deltas.

## Why this differs from the earlier door fix

The previous coalescer handled **two-half consistency** and duplicate
block packets. This change addresses the **order in which the public client
receives authoritative block states versus prediction acknowledgement**.

It does NOT introduce an arbitrary acknowledgement delay. ACK timing is
driven by receiving and applying Paper's actual completed mutation.

## Testing

- Open and close a normal oak door repeatedly while standing still.
- Try both the top and bottom halves, different hinge directions and
  orientations, and an iron door powered by redstone (iron doors shouldn't
  directly toggle from player use).
- Verify the door changes once visually for one physical click, and
  the two halves always agree.
- Rapidly double-click; a duplicate packet should not toggle twice.
- Test nearby players observing the same door.
- Test trapdoors/levers/buttons (existing behavior is intentionally unchanged).
- Confirm the earlier 0.2.6.17 inventory and sneak-to-place tests still pass.
- Stop Paper briefly and click: predicted action should not remain stuck
  after a rejected/failed mutation. Check Gateway logs for the fallback.

## Limits

This is a targeted fix for ordinary doors. Full general client prediction
reconciliation for all block actions and cross-shard reordering is a
separate engineering milestone. In particular, a real-world game-client
test is necessary: unit tests validate payload safety and builds, not
Minecraft's animation/frame-level client behavior.

The private Gateway→Paper vanilla player session is also not yet wrapped
in a separate mTLS game tunnel (see the existing 0.2.6.13 notes).

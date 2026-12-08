# General block prediction reconciliation (0.2.6.19)

This draft extends the confirmed 0.2.6.18 door fix to local block use, placement and breaking. Install matching Gateway and Paper adapter JARs. No configuration migration.

- Paper returns compact, versioned final block states for local simple interactables, single-block placements, door/bed/tall plant placement, and breaking (including the other half when present).
- Rejected local mutations return bounded current-state corrections when the owner has those chunks loaded.
- Gateway validates the shard, dimension, target, immediate neighbours and ownership. It applies the reply on the world tick before cumulatively acknowledging the client. A bounded per-coordinate version fence suppresses reordered pushes, including old door states after a break.
- Per-player acknowledgement tracking prevents a later immediate or completed action from clearing an earlier pending sequence. Local mutation RPCs for a player run in submission order, independent of other players.
- No second speculative block write is made in Gateway. Paper's existing inventory authority, permission checks and mutation rules are retained.

## Live validation

1. Toggle doors (both halves), trapdoors, fence gates, levers and buttons. Observe with another client.
2. Place/break normal blocks, stairs/slabs, beds, doors and tall plants; try all orientations and chunk boundaries.
3. Repeat creative and survival mining and placement, including rapidly switching between different actions and rejected actions.
4. Test quick sequences and two players on the same blocks. Test button release and redstone-driven changes after reconciliation.
5. Reject a placement with an occupied target or an empty Paper hand; check for ghost blocks/items. Disconnect/reconnect Paper during an action and verify the client is corrected.
6. Re-test ordinary door behavior and through-portal interactions; the portal projection/refresh path remains separate.

## Scope and limitations

This is a block-mutation prediction patch, not a complete implementation of all vanilla predicted gameplay. Through-portal ACK timing, item-use/inventory and entity packet predictions are separate mechanisms and are not generalized here. Existing Paper block interaction semantics, including deduplication and simulated buttons, are unchanged. Cache fallback on timeout or a missing/invalid response uses the Gateway's current world, not a fresh Paper read; eventual live/snapshot refresh is still required. Version fencing is bounded and short-lived and uses the shard's timestamp/sequence; chunk snapshot application and session epochs are not redesigned. The real backend inventory packet socket remains separate from mesh RPC. Live testing is necessary, particularly for very rapid chained placement where Gateway's cached block may lag, cross-shard structures and high latency.

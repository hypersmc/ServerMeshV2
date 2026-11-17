# Paper-owned drop and pickup authority fix

Version: `0.2.4.1`

## Problem

The v0.2.4 gateway forwarded window-0 inventory packets to the active Paper player, but `Q` and `Ctrl+Q` still used the older gateway semantic item-drop path. That path spawned an item entity on the shard and removed the item only from Minestom's shadow inventory. Paper still retained the original item, so the next Paper-to-Paper inventory snapshot restored it while the dropped entity continued to exist.

Gateway semantic pickup had the inverse problem: it removed the shard entity and added the item only to Minestom's shadow inventory instead of the authoritative Paper inventory.

## Correct authoritative flow

For a player with Paper-owned inventory authority:

1. The frontend `DROP_ITEM` or `DROP_ITEM_STACK` digging packet is converted losslessly from Minestom's 1.21.7 wire model to MCProtocolLib's 1.21.7 player-action packet.
2. The packet is sent to the active verified Paper backend session.
3. Paper validates and removes the exact item, including data components and plugin metadata.
4. Paper fires the normal Bukkit/Paper item-drop events and spawns the real item entity.
5. Paper's inventory correction is relayed to the public client and Minestom shadow inventory.
6. The shard entity stream later exposes the real Paper item entity to the public client.

The frontend packet is consumed by the backend-player layer, so the legacy gateway semantic drop code cannot also execute.

Because the final inventory export uses a separate node request from the private Paper TCP session, a drop immediately followed by crossing could otherwise race the final snapshot. The gateway records the last forwarded Paper inventory action and, before final handoff capture, waits for the corresponding Paper inventory response plus a short quiet period. If Paper sends no correction (for example, a plugin cancels the drop), the wait is bounded and the authoritative Paper snapshot is still exported.

## Handoff safety

Drop packets are classified as Paper-owned inventory packets. If the backend session exists but is preparing, activating, closing, or temporarily non-controlling, the packet is consumed without falling through to Minestom. This is intentionally fail-closed: an item may need to be dropped again after authority stabilizes, but it cannot be duplicated by two inventory owners.

Gateway proximity pickup is also skipped whenever an active or standby Paper session participates in inventory authority. The real Paper player performs native pickup and therefore changes the same inventory later exported during handoff.

## Legacy fallback

The existing gateway semantic item drop and pickup implementation remains available only for players that do not currently have Paper-owned inventory authority.

## Runtime checks

- Drop one item with `Q`, cross A to B, and confirm it does not return.
- Drop a full stack with `Ctrl+Q`, cross, and confirm it does not return.
- Return to A and confirm only the world entity exists.
- Repeat with damaged, enchanted, named, lore-bearing, and plugin-custom items.
- Pick an item up and immediately cross; the item must remain in the Paper inventory.
- Spam drop while crossing; packets during the non-controlling handoff window must be denied rather than applied twice.
- Verify Bukkit `PlayerDropItemEvent` and `EntityPickupItemEvent` fire once on the authoritative shard.

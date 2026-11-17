# Container shift-click / multi-viewer sync hotfix

Build target: `ServerMeshV2-container-shift-sync-hotfix`.

This hotfix follows the first container revision-sync build. Basic shared
chest/barrel editing worked, but two issues showed up when multiple gateway
players had the same container open:

- updates were visibly slow because other viewers waited for the Paper
  write-back round trip before their GUI changed;
- shift-clicking items out of a container could race with stale open-session
  contents and create incorrect local results, especially when another viewer
  still had the older inventory open.

## What changed

The gateway container session handling now has three extra protections:

1. **Pre-click stale guard**

   `InventoryPreClickEvent` checks whether the session has an older block entity
   revision than the latest Paper-authoritative snapshot in `BlockEntityStore`.
   If so, the click is cancelled before Minestom moves any items locally, and
   the open container is refreshed first.

2. **Local preview fan-out**

   After Minestom applies a local click, the gateway snapshots the source
   container and immediately previews that top-inventory state into the other
   open gateway sessions for the same block position. Paper is still authority;
   the later Paper response/delta corrects the view if needed. This makes
   shift-click removals feel much less delayed for the other players.

3. **Coalesced write-back**

   Rapid clicks now coalesce while a write-back is already in flight. Instead
   of sending multiple requests with the same old `baseRevision`, the gateway
   queues the latest post-click inventory state and sends it after Paper replies
   with the newest revision. This prevents shift-click bursts from being rejected
   as stale and then refreshing over the player's latest local action.

## Still intentionally limited

This is still container-state sync, not full player-inventory authority. Items
moved into the gateway player's inventory are still owned locally by the gateway
for now. A later player-inventory bridge should make Paper authoritative for the
player inventory as well.

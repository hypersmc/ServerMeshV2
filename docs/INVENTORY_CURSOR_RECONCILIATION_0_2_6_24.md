# Inventory cursor reconciliation (0.2.6.24)

Feedback: clicking an item inside the inventory stopped working after the native-break update. This is not ground-item pickup.

The Gateway click bridge is unchanged between 0.2.6.22 and 0.2.6.23; the exact live failure is not yet isolated. Paper already resends inventory after creative slot edits because accepted client-predicted actions may otherwise omit slot/cursor updates, leaving Gateway's inventory shadow stale. Extend that existing correction to accepted ordinary inventory clicks and drags, coalesced to at most one update per player per tick, only for the same controlling backend session. Gateway also records forwarded click, creative and recipe actions in its existing inventory handoff-settle mechanism before dispatch.

No local inventory writes, no second pickup path, no change to dropped-item collection, native breaking or packet hashes. Paper remains authoritative. This is a targeted synchronization attempt, not a confirmed root-cause fix. Full menu corrections add traffic when actively clicking. A server-side rejected click or protocol mismatch may require further investigation.

Live test: normal left/right clicks, split stacks, cursor swaps, shift-click, drag, creative inventory/hotbar, chest menus, rapid clicks, and crossing a shard border after a click. Check whether items stick to the cursor, whether they snap back, and whether both frontend and Paper agree. Inspect Gateway logs for Paper inventory packet forward/response relay failed. Install matched JARs; no config migration.

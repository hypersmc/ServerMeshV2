# 0.2.6.35 — local native interaction audit, part one

Baseline .34: user reported all ten piston/regression tests passed. .33 twelve reported tests passed.

## Changes
- Send current frontend input flags before native use/menu and during controlling backend movement, only when changed. Pinned Minestom 2025.07.14-1.21.7 exposes Player.inputs() and MCProtocolLib 1.21.7-1 supplies ServerboundPlayerInputPacket with matching seven flags.
- Allow native placement of selected blocks while sneaking, and ordinary block items while sneaking except paired doors/beds. Maintain local shard, reach, game mode and Paper inventory authority checks. Existing non-sneaking paired door/bed paths remain.
- Native utility routing for bell, campfire, soul campfire, decorated pot, chiseled bookshelf and lectern (empty lectern; existing GUI branch handles a lectern with a book). Bell block actions and sounds use existing controlling-session relay.
- Native placement for slabs, fences and walls, including their vanilla waterlogged placement state where the existing local target checks permit it.
- Allow selected explicitly item-sensitive off-hand utility uses (hoe, compass, music disc, candle), still reject duplicate off-hand toggles. Existing native GUI main-hand restriction remains.
- Add policy unit tests. No changes to .34 piston hold or .33 versioned state barrier.

## Remaining audit
Existing Paper event handlers publish multi-place, entity-change-block and fluid-flow states; these are not proof of gameplay parity. Check in-game before rewriting. Falling block entity animation remains part of entity work. Bucket use in air and full off-hand semantics are not implemented here; some main-hand interactions may consume the action before off-hand is sent. Extra input flags may affect backend movement; regression-test sprint/sneak and handoff. Bell effects currently depend on the controlling Paper session. Decorated pot wobble and other transient effects, campfire item visuals, lectern book rendering, beacon/conduit effects and portal/gateway visual parity are not claimed. Cross-shard operations remain out of scope.

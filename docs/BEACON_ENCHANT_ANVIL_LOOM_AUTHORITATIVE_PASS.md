# Beacon / Enchanting Table / Anvil / Loom Authoritative Pass

This pass moves beacon, enchanting table, anvil-family blocks, and loom out of the read-only visual GUI fallback and into the transient Paper-authoritative workstation flow.

## Design

The gateway still owns the open Minestom window and client responsiveness, but Paper is the authority for real workstation state:

- gateway sends input slots, selected button/menu state, rename text, and beacon effect choice
- Paper validates the block type and computes vanilla-facing result/state
- Paper returns slots, result preview/taken item, recipe/options where needed, and GUI property data
- gateway applies slots and vanilla window properties without inventing persistent world state

A small shared `WorkstationDataCodec` was added for screen-specific state (`button`, `rename`, beacon effects, anvil repair cost, enchantment offer fields, loom selected pattern). This avoids adding ad-hoc packet-specific fields to every workstation record.

## Blocks added

### Beacon

- opens as a transient Paper-backed workstation
- payment slot is routed to Paper
- `ClientSetBeaconEffectPacket` is bridged via reflective packet handling so the code does not hard-depend on one Minestom packet snapshot
- Paper validates beacon tier/payment/effect choices
- Paper updates the real Bukkit `Beacon` block state and consumes one payment item
- gateway applies beacon power/effect window properties

### Enchanting Table

- opens as a transient Paper-backed workstation
- item + lapis slots are routed to Paper
- enchant button clicks are bridged as workstation button actions
- Paper computes enchantment offers from local bookshelf power and sends vanilla window properties
- Paper applies enchantment result to the item slot and consumes lapis

Note: ServerMesh does not yet model real player XP/level cost in the gateway player state, so this pass consumes lapis and creates the Paper-authored item result but does not subtract XP levels yet.

### Anvil / Chipped Anvil / Damaged Anvil

- all anvil-family blocks use the same transient workstation definition
- rename text from `ClientNameItemPacket` is bridged to Paper
- Paper computes a result preview and repair cost
- supports:
  - rename
  - same-material durability repair
  - enchantment/book merge using Paper enchantment metadata
- gateway applies the anvil repair-cost window property

Note: XP level payment/bypass is not yet enforced because gateway player XP authority is not modeled yet.

### Loom

- opens as a transient Paper-backed workstation
- banner, dye, and pattern-item slots are routed to Paper
- pattern button selections are stored as menu state
- Paper validates banner/dye/pattern item rules and returns preview/taken result
- gateway applies loom selected-pattern window property

## Compatibility notes

- Existing stonecutter behavior was not reworked in this pass; it remains the known deferred issue.
- Smithing/crafting/cartography/grindstone paths continue to use the existing workstation contract.
- `WorkstationActionRequest` and `WorkstationSnapshot` received append-only fields plus backwards-compatible constructors so older callsites keep compiling.

# Workstation Deterministic Shift-Click All GUI Pass

This pass extends the clean ServerMesh-owned workstation shift-click path to the remaining transient workstation GUI blocks.

## Motivation

The crafting-table shift-click fix showed that letting Minestom locally predict special workstation menu movement can create fake inventory duplicates, stale preview stacks, or apparent item loss. These GUI windows are Paper-authoritative in ServerMesh, so the gateway should own the local shift transfer and then ask Paper to evaluate the resulting input state.

## Covered workstations

`WorkstationShiftTransactionHandler` now handles deterministic shift-click movement for all transient workstation definitions:

- crafting table
- stonecutter
- smithing table
- anvil / chipped anvil / damaged anvil
- beacon payment slot
- cartography table input movement
- grindstone input movement
- enchanting table item/lapis slots
- loom banner/dye/pattern slots

This does not claim that all dependent data-component phases are complete. Cartography still depends on used-map data, grindstone repair still depends on damaged item data, enchanting still needs survival/creative polish, and loom still needs banner/output placement data work. This pass only makes shift-click item movement deterministic and stops local Minestom prediction from fighting the Paper-authoritative state.

## Slot routing

The new routing is intentionally conservative:

- cartography accepts filled maps into slot 0 and map/paper/glass pane additions into slot 1
- grindstone accepts items into the first empty input slot
- enchanting accepts lapis into slot 1 and other enchantable candidates into slot 0, with Paper still deciding validity
- loom accepts banners into slot 0, dyes into slot 1, and banner pattern items into slot 2

If an item does not match the known input shape, the click is cancelled and the workstation is refreshed instead of allowing a speculative local menu mutation.

## Authority model

The gateway only moves input stacks locally after proving the player source slot. Result/preview slots are cleared and repopulated only by Paper evaluation. Taking result slots remains Paper-authoritative.

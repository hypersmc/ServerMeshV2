# GUI block correct-window pass

This pass fixes the issue shown in the colored test-grid screenshot:

- green row: chest-like containers already opened with acceptable GUI windows;
- red area: many GUI blocks either opened as the wrong generic chest window or did not open at all.

## What was fixed

Gateway container opening now uses the block entity type to choose the closest matching `InventoryType` instead of only choosing by raw slot count.

Paper-backed blocks now get block-specific windows for furnace, blast furnace, smoker, brewing stand, hopper, dispenser, dropper, crafter, and shulker boxes.

Non-container GUI blocks now open read-only visual gateway GUI shells so the client sees the correct window type instead of no GUI.

## What is intentionally not complete

This pass does not implement each block's special server-side logic. The visual shell blocks are not yet Paper-authoritative gameplay systems.

Examples:

- crafting output is not computed;
- anvil rename/repair costs are not computed;
- enchanting offers are not generated;
- beacon payments/effects are not applied;
- stonecutter recipes are not populated;
- lectern book/page behavior is not bridged.

Those should be finished one block GUI family at a time after the opening/window correctness is verified.

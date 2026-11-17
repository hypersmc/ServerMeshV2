# GUI transaction slot structure fix

Baseline: `ServerMeshV2-gui-transaction-layer.zip`.

This pass stops hotfixing the furnace/brewing shift-click path in place and starts separating the GUI inventory code into maintainable helpers.

## Changed behavior

- Shift-click into furnace-family/brewing stand inventories is still handled as one deterministic transaction.
- The transaction now distinguishes top-inventory clicks from player-inventory clicks instead of treating every event slot as a raw window slot.
- Player-inventory clicks first use the Minestom `PlayerInventory` slot directly (`0..8` hotbar, `9..35` main inventory), then fall back to raw-window conversion only when needed.
- The exact clicked player stack must be found before the container is mutated. If the source slot cannot be proven, the click is cancelled and refreshed instead of guessing.
- Empty furnace output slots are cancelled locally so players cannot place items into the Paper-generated output slot.
- Non-empty furnace output slot clicks remain allowed so players can take the result. Paper still rejects invalid output mutations during write-back.

## Structure cleanup started

New package:

```text
com.servermesh.gateway.inventory
```

New helper classes:

- `GatewayInventorySlots`
  - raw window slot -> player inventory slot conversion
  - player storage slot ranges
  - main-inventory-then-hotbar destination order
- `SpecialGuiRules`
  - furnace/brewing special GUI identification
  - furnace output slot rule
  - shift-click destination rules
  - fuel/bottle/brewing ingredient classification

This keeps the four slot spaces from being mixed inside `BlockInteractionRouter`:

1. client/window raw slots
2. top inventory slots
3. Minestom `PlayerInventory` storage slots
4. Paper/Bukkit container slots

## Still intentionally not finished

`BlockInteractionRouter` is still too large. This pass only extracts the highest-risk GUI slot/rule logic first so future refactors can move container sessions, sync requests, virtual GUI handling, item entity drops, and block mutation routing into their own classes one at a time.

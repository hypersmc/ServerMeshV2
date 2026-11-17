# Paper Block Data Command Spam Fix

## Problem

The first pass used vanilla `/data modify block ...` commands to persist fields that were proven visible in `/data get block`, including:

- beacon `primary_effect` / `secondary_effect`
- crafter `disabled_slots`

On Paper this produced console spam such as:

```text
Modified block data of x, y, z
Nothing changed. The specified properties already have these values
```

A silent Bukkit `CommandSender` proxy was not enough because the vanilla command feedback can still reach the server console outside of normal Bukkit `sendMessage` delivery.

## Fix

### Crafter

Crafter disabled slots now use Paper's typed `Crafter` `BlockState` API as the primary persistence path instead of dispatching `/data modify`.

The plugin:

1. Computes the requested disabled-slot mask from `BlockEntityGuiState`.
2. Skips the write when the current/cached mask already matches.
3. Calls `Crafter#setSlotDisabled(slot, disabled)`.
4. Calls `crafter.update(true, false)`.
5. Verifies the resulting Paper state with `Crafter#isSlotDisabled(slot)`.

This avoids command feedback entirely while still writing the real crafter block entity state.

### Beacon

Beacon persistence now prefers the direct reflected NMS block-entity writer first. The `/data` command path remains only as a fallback because it was the first path proven to persist `primary_effect` correctly in this runtime.

When fallback commands are used, the plugin also temporarily suppresses boolean command-feedback gamerules while dispatching the command:

- `sendCommandFeedback`
- `logAdminCommands`
- `commandBlockOutput`

The values are restored immediately afterward.

## Notes

- Paper remains authoritative for block/entity state.
- Crafter no longer dispatches `/data modify block ... disabled_slots ...` during normal gateway updates.
- If beacon fallback commands still print feedback on a specific Paper build, the next step is to harden the NMS beacon writer further instead of adding more command wrappers.

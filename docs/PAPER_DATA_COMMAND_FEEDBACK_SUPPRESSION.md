# Paper Data Command Feedback Suppression

## Background

ServerMesh temporarily used vanilla `/data modify block ...` commands from the Paper adapter to persist fields that were proven with `/data get block`, especially beacon `primary_effect` and crafter `disabled_slots`.

A first attempt used a silent Bukkit `CommandSender` proxy. That did not fully suppress Paper/Minecraft console feedback on some builds; messages such as these still appeared:

```text
Modified block data of x, y, z
Nothing changed. The specified properties already have these values
```

## Current approach

### Crafter

Crafter no longer uses `/data` commands for disabled slots. It uses Paper's typed `Crafter` `BlockState` API and verifies `Crafter#isSlotDisabled(slot)` afterward.

### Beacon

Beacon now prefers the direct reflected NMS block-entity writer first. The `/data` command path remains as a fallback only.

When fallback commands are needed, ServerMesh temporarily suppresses command-feedback gamerules while dispatching and restores them immediately afterward:

- `sendCommandFeedback`
- `logAdminCommands`
- `commandBlockOutput`

## Next step if beacon fallback still logs

If beacon still emits command feedback on a specific Paper build, do not add more wrapper senders. Harden the direct NMS beacon writer until the fallback command is no longer needed for that runtime.

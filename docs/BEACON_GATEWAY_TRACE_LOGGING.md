# Beacon Gateway Trace Logging

This pass does not change the beacon commit semantics. It adds targeted trace logging so the next failure report can show where the beacon selection data disappears.

## Why

Manual testing proved that the direct Paper command works:

```mcfunction
/data modify block <x> <y> <z> primary_effect set value "minecraft:haste"
```

But ServerMesh did not print the Paper-side data-command log. That means the selected effect may be lost before Paper persistence is reached, or the beacon confirm action may not be routed to the expected shard/action handler.

## Gateway logging

A shared beacon workstation trace flag exists on both the gateway and Paper adapter. It is disabled by default now that the packet/persistence path has been diagnosed. Enable it only while debugging beacon behavior:

Gateway `configs/gateway.json`:

```json
"beaconWorkstationDebug": true
```

Paper adapter `config.yml` / `configs/east-paper-adapter-config.yml`:

```yaml
beaconWorkstationDebug: true
```

With it enabled, the gateway prints lines prefixed with:

```text
[gateway][beacon-trace]
```

The log covers:

- `ClientSetBeaconEffectPacket` capture
- raw/reflected/normalized primary and secondary effect values
- current beacon payment slot at packet time
- updated `actionData`
- built `WorkstationActionRequest` sequence/owner/endpoint/action/reason/items
- dispatch start/response/failure
- response application back into the gateway GUI
- local beacon selection reapplication

## Paper logging

With `beaconWorkstationDebug: true`, the Paper adapter logs beacon workstation requests with:

```text
ServerMesh beacon trace seq=...
```

The log covers:

- request receipt
- resolved block type/authority
- request contents reconstructed from gateway snapshots
- compute path action data, tier, selected effects, payment item
- each validation rejection reason
- persistence attempt and result
- response snapshot/guiData returned to the gateway

## How to use

Open the beacon through the gateway, add valid payment, select an effect, and confirm. Then compare:

1. Gateway log: Did it capture `ClientSetBeaconEffectPacket` and normalize `primary=minecraft:<effect>`?
2. Gateway log: Did it build and dispatch `action=beacon_confirm` with that same `actionData`?
3. Paper log: Did it receive the same sequence/action/data?
4. Paper log: Did it enter `computeBeaconWorkstation confirm=true`?
5. Paper log: Did it attempt `persistBeaconSelection(...)`?
6. Paper log: Did it dispatch `/data modify block ... primary_effect set value ...`?

This should identify whether the missing data is packet capture, gateway request construction, transport/routing, Paper request decoding, validation, or final block-entity persistence.

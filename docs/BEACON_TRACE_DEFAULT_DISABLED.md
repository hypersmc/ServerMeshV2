# Beacon Trace Logging Disabled By Default

The dedicated beacon gateway/Paper trace logs are now opt-in.

## Changed

- Gateway `GatewayConfig.beaconWorkstationDebug` now defaults to `false`.
- `configs/gateway.json` sets `beaconWorkstationDebug` to `false`.
- Paper adapter config now has `beaconWorkstationDebug`, defaulting to `false`.
- `servermesh-node-paper-adapter/src/main/resources/config.yml` and `configs/east-paper-adapter-config.yml` include `beaconWorkstationDebug: false`.
- Paper-side `ServerMesh beacon trace ...` logs, beacon confirm info logs, and beacon data-command dispatch info logs are guarded behind this flag.

## Re-enable for debugging

Gateway:

```json
"beaconWorkstationDebug": true
```

Paper adapter:

```yaml
beaconWorkstationDebug: true
```

Leave this disabled for normal testing unless beacon packet decoding, payment validation, or block-entity persistence needs to be traced again.

- 2026-05-14: Paper data command feedback is now suppressed via silent command dispatch; see `PAPER_DATA_COMMAND_FEEDBACK_SUPPRESSION.md`.


## Follow-up

See `PAPER_BLOCK_DATA_COMMAND_SPAM_FIX.md` for the later fix that removes the crafter `/data` command path and prefers direct beacon block-entity writes before falling back to command dispatch.

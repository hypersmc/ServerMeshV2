# Portal preview full-depth render fix

The staged preview model made the outside preview only one block deep by default. That
looks wrong when the first block behind the destination portal is air: the gateway sends
a fake air block, but the player does not see meaningful target-world blocks until they
move closer to the portal.

This pass adds:

```json
"portalPreviewStagedDepthEnabled": false
```

When disabled, the preview always renders `portalPreviewDepthBlocks` blocks from the
portal plane. This keeps the depth anchored to the portal itself while making the target
world visible again during portal-preview testing.

The staged fields remain available:

- `portalPreviewOutsideDepthBlocks`
- `portalPreviewFullDepthDistanceBlocks`
- `portalPreviewRampStartDistanceBlocks`

Set `portalPreviewStagedDepthEnabled` back to `true` later if/when we want to tune the
outside/entering/deep preview ramp again.

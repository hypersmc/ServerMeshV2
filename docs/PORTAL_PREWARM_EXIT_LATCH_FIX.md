# Portal prewarm and exit-latch fix

This pass responds to the portal test video where the action bar showed repeated `minecraft:overworld -> minecraft:the_nether` and `minecraft:the_nether -> minecraft:overworld` transfers while the player was still near/inside the portal.

## Changes

- Added `portalTransferRequireExitAfterTransfer`.
  - After a successful portal transfer, the player must leave the portal blocks in the destination dimension before another transfer can fire.
  - This prevents a destination portal from immediately bouncing the player back, especially while `clientDimensionTypeSwitchingEnabled=false` is being used to debug preview/chunk loading without the vanilla dimension loading screen.

- Added preview-time target chunk prewarm.
  - While the player is looking through/approaching a valid portal preview, the gateway now sends `/prewarmChunks` to the target shard and asks the target gateway instance to load nearby chunks before the real transfer.
  - Controlled by `portalPreviewPrewarmRadiusChunks` and `portalPreviewPrewarmRefreshMillis`.

## New config

```json
"portalTransferRequireExitAfterTransfer": true,
"portalPreviewPrewarmRadiusChunks": 2,
"portalPreviewPrewarmRefreshMillis": 1000
```

## Notes

This does not remove the real vanilla loading screen when `clientDimensionTypeSwitchingEnabled=true`; that transition is controlled by the client when the server changes the real dimension type. With `clientDimensionTypeSwitchingEnabled=false`, the new exit latch should prevent repeated test-mode portal bouncing.

# Live block delta alias spam fix

This patch hardens the gateway live block/block-entity delta bridge after the first real Paper portal/dimension tests.

## Problem

Paper adapter instances may still advertise a plugin `shardId` that does not exactly match the gateway route id. Earlier entity delta handling learned to canonicalize those aliases, but live block/block-entity deltas still compared the payload shard id directly with the gateway route owner.

That produced console spam like:

```text
[gateway] ignored block delta from overworld-main-west for 26,59,12 owned by east
```

The spam was especially visible around shard borders and after persistent Paper adapters reconnected.

## Fix

`PaperLiveBlockBridge` now mirrors the entity bridge behavior:

- resolves live block/block-entity deltas through a canonical gateway route id
- accepts unknown Paper adapter shard aliases by using strict dimension + block-position ownership when possible
- rewrites accepted deltas/snapshots to the canonical gateway route shard id before applying them
- keeps strict ownership checks for live authority
- suppresses repeated ignored-delta logs unless live block bridge debug is enabled

This keeps Paper-side aliases survivable while avoiding repeated console spam.

## Important configuration note

The cleanest production/dev setup is still to make every Paper adapter `shardId` exactly match the corresponding gateway route `shardId`, and to make every Paper adapter's `bounds` match that route.

For example, if the gateway route is:

```json
{ "shardId": "east", "dimension": "minecraft:overworld" }
```

then the matching Paper adapter should use:

```yaml
shardId: east
dimension: minecraft:overworld
```

Alias handling is a tolerance layer, not a replacement for unique and consistent shard ids.

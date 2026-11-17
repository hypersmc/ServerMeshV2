# Package structure reorganization

This pass reorganized the ServerMeshV2 Java packages so the source tree is no longer a flat list of unrelated classes.

## Why

The gateway and common modules had grown into root-package dumps. That made it hard to tell whether a class belonged to routing, world/chunk streaming, player authority, node transport, Paper live deltas, container GUI handling, or shard lifecycle management.

This change is intentionally structural: behavior should stay the same, while classes now live in packages that describe their responsibility.

## Common DTO/domain packages

`servermesh-common` is now split by protocol/domain area:

- `com.servermesh.common.protocol` - generic protocol acknowledgements.
- `com.servermesh.common.routing` - shard route and region bounds DTOs.
- `com.servermesh.common.world` - chunk snapshots, block mutations, block deltas, and chunk prewarm requests.
- `com.servermesh.common.blockentity` - block entity snapshots, deltas, item snapshots, and update requests.
- `com.servermesh.common.entity` - semantic mesh entity snapshots, entity stream requests, interactions, and transfer DTOs.
- `com.servermesh.common.player` - player authority, state, visibility, damage, respawn, input, and shadow DTOs.
- `com.servermesh.common.node` - shard/node status DTOs.

## Gateway packages

`servermesh-gateway` is now organized around major gateway responsibilities:

- `com.servermesh.gateway.server` - gateway entrypoint.
- `com.servermesh.gateway.config` - gateway config model.
- `com.servermesh.gateway.routing` - region/shard lookup.
- `com.servermesh.gateway.authority` - player authority and handoff routing.
- `com.servermesh.gateway.chunk` - chunk generation, snapshot application, and interest-window preloading.
- `com.servermesh.gateway.block` - block entity cache and Paper-originated live block/block-entity deltas.
- `com.servermesh.gateway.entity` - semantic/live entity streaming.
- `com.servermesh.gateway.player` - player state sync and player visibility.
- `com.servermesh.gateway.interaction` - block/entity/player interaction routing.
- `com.servermesh.gateway.inventory` - container GUI/session/shift-click helper layer.
- `com.servermesh.gateway.node` - gateway-side node clients and persistent request/reply transport.
- `com.servermesh.gateway.lifecycle` - shard health, offline cleanup, and lifecycle guardrails.

## Demo node packages

`servermesh-node` is now split into:

- `com.servermesh.node.server` - standalone demo node entrypoint/logic.
- `com.servermesh.node.config` - demo node config.
- `com.servermesh.node.http` - small demo HTTP server wrapper.

## Paper adapter packages

`servermesh-node-paper-adapter` is now split into:

- `com.servermesh.paper.plugin` - Bukkit/Paper plugin entrypoint.
- `com.servermesh.paper.config` - Paper adapter config.
- `com.servermesh.paper.http` - Paper adapter HTTP server wrapper.
- `com.servermesh.paper.event` - public Paper adapter events.

`plugin.yml` now points at `com.servermesh.paper.plugin.ServerMeshPaperAdapterPlugin`.

## Build entrypoints updated

The Maven shade entrypoints were updated to the new packages:

- Gateway: `com.servermesh.gateway.server.MeshGatewayServer`
- Demo node: `com.servermesh.node.server.MeshShardNode`

## Notes

This was a package-layout cleanup, not a gameplay behavior change. The current container/shift-click logic from the previous working baseline was kept intact.

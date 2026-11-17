# Portal Transfer Paper Resolve Fix

This patch fixes the first compile break from `AuthorityRouter` after dimension routing and moves portal destination resolution into the real Paper adapter contract.

## Compile fix

`AuthorityRouter` now captures final local copies of `dimension` and `previousShardId` before using them from `Optional` lambdas during handoff cooldown/failure paths.

## Paper-backed portal resolve endpoint

Added common protocol records:

- `PortalResolveRequest`
- `PortalResolveResponse`

Added node endpoint:

- `/portal/resolve`

Added `MeshNodeClient.resolvePortal(...)` and implementations for both HTTP and persistent request/reply transports.

## Paper adapter integration

The Paper plugin now registers `/portal/resolve` through `PaperHttpRouteRegistrar` and handles persistent transport operation `MeshNodeEndpoints.PORTAL_RESOLVE` through `PaperNodeActionService`.

New Paper service:

- `com.servermesh.paper.portal.PaperPortalService`

The gateway still detects portal entry and owns player transfer, but now the target Paper shard is asked to validate/resolve the destination before the gateway moves the player.

For Nether portals, the Paper service can:

1. load the target chunk;
2. search nearby real `NETHER_PORTAL` blocks;
3. return a safe landing near an existing target portal;
4. optionally create a simple target Nether portal when none is found;
5. return a safe fallback landing if portal creation is disabled.

This is the first step away from fake-node-only portal handling. Portal destination state is now Paper-backed.

## Config

Paper adapter `config.yml` now includes:

```yaml
portalResolve:
  searchRadiusBlocks: 128
  verticalSearchBlocks: 32
  autoCreateNetherPortals: true
```

## Still pending

- Full vanilla portal search parity.
- Exact portal orientation/axis matching.
- End platform/gateway special handling.
- Client dimension registry polish.
- Fake portal preview pocket.

## Compile follow-up

See `PORTAL_TRANSFER_NODECONFIG_COMPILE_FIX.md` for the standalone `NodeConfig.dimension` field-access compile fix. The Paper plugin resolver remains the production implementation.

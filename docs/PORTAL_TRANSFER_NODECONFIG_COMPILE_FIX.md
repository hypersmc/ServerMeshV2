# Portal transfer NodeConfig compile fix

This patch fixes the standalone node compile error introduced during the Paper-backed portal resolve pass.

## Problem

`servermesh-node` uses a mutable `NodeConfig` class with public fields, including:

```java
public String dimension = MeshDimension.OVERWORLD;
```

The previous portal resolve fallback path accidentally treated it like a record/accessor and called:

```java
config.dimension()
```

That caused Maven compile errors in `MeshShardNode`.

## Fix

`MeshShardNode#handlePortalResolve` now reads and normalizes the field directly:

```java
String nodeDimension = MeshDimension.normalize(config.dimension);
```

It also normalizes the requested target dimension before comparing.

## Paper plugin note

The production portal destination resolver remains implemented in the Paper adapter through:

- `com.servermesh.paper.portal.PaperPortalService`
- `PaperNodeActionService#resolvePortal`
- `PaperHttpRouteRegistrar` route registration for `/portal/resolve`
- persistent transport operation `MeshNodeEndpoints.PORTAL_RESOLVE`

The standalone node endpoint is only a compatibility/dev fallback so the shared `MeshNodeClient` contract remains buildable.

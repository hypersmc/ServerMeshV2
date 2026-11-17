# Paper Config Access Hotfix

The package reorganization moved the Paper adapter entrypoint into:

```text
com.servermesh.paper.plugin
```

and the Paper config holder into:

```text
com.servermesh.paper.config
```

`ServerMeshPaperAdapterPlugin` still intentionally reads config values directly because `PaperNodeConfig` is an immutable value holder. After the package split, those fields were still package-private, which caused the real Maven build to fail with errors like:

```text
shardId is not public in com.servermesh.paper.config.PaperNodeConfig; cannot be accessed from outside package
```

## Fix

All immutable config fields in `PaperNodeConfig` are now `public final`, matching the access style already used by the gateway/node config classes and preserving the existing plugin code without a risky behavioral rewrite.

Also updated the example Paper listener import to the new event package:

```text
com.servermesh.paper.event.ServerMeshBlockMutationEvent
```

## Runtime behavior

No gameplay/container/shard behavior was changed by this hotfix. This only fixes the visibility issue introduced by the package-structure reorganization.

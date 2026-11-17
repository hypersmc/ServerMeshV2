# Command output native sender hotfix

Version: `0.1.7`

ServerMesh v0.1.7 corrects the command-output capture implementation introduced in v0.1.6.

## Root cause

The v0.1.6 capture sender implemented the public Bukkit `CommandSender` API directly. That is sufficient for some legacy plugin commands, but modern Paper and vanilla commands convert their sender to a native command source. Paper only accepts its recognized CraftBukkit sender types and its own feedback-forwarding sender. The custom ServerMesh sender therefore failed with:

```text
Cannot make com.servermesh.paper.command.CapturingConsoleCommandSender a vanilla command listener
```

The exception escaped the persistent request and caused the gateway to retry over HTTP, where the same command path would fail again.

## Fix

- ServerMesh now constructs Paper's own native `io.papermc.paper.commands.FeedbackForwardingSender` at runtime.
- The Paper implementation class is accessed reflectively so the plugin still compiles against `paper-api` rather than depending on mapped Paper server internals.
- Paper's sender is already recognized by its vanilla command conversion path and forwards synchronous feedback as Adventure components.
- Adventure output is serialized into the existing mesh command response and displayed by the gateway.
- Command-dispatch or capture-construction failures are converted into a replay-cached `PlayerCommandResponse` instead of escaping and triggering a duplicate transport fallback attempt.

## Temporary limitation

This remains a console-authority command source. It is not a Bukkit `Player`. Real player commands, player-specific plugin behavior, asynchronous output, and GUI-opening commands remain part of the backend-player session roadmap.

## Expected diagnostics

```text
[paper-adapter] mesh command player=HypersMC shard=overworld-main-east command=/pl dispatched=true sender=native-feedback outputMessages=1 elapsed=2ms
```

```text
[gateway] command routed player=HypersMC shard=overworld-main-east command=/pl dispatched=true outputMessages=1
```

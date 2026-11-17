# Command output completion

Version: `0.1.6`

ServerMesh v0.1.6 completes the temporary Paper console-proxy command bridge introduced in v0.1.5.

## What changed

- Paper commands are still restricted by `playerCommandConsoleProxy.allowedRoots`.
- The temporary command sender now captures synchronous Bukkit/Paper command output instead of discarding it on the shard.
- Adventure components are serialized as JSON and returned across persistent or HTTP mesh transport.
- A legacy-text fallback accompanies every output message so output remains readable if component decoding fails.
- The gateway sends the returned messages to the originating Minestom player in their original order.
- Replayed requests return the cached response and do not execute the command twice.
- Commands that dispatch successfully but produce no synchronous output return a clear fallback status.
- Output is capped at 256 messages per command to prevent an unbounded mesh response.

## Temporary limitation

The sender remains a console-authority `CommandSender`, not a Bukkit `Player`. Commands that require `sender instanceof Player`, player locations, player inventories, or a real backend network session remain part of the planned backend-player work.

Command output produced asynchronously after `Bukkit.dispatchCommand(...)` returns is not included in this request/reply bridge. Real backend player sessions will eventually carry that output through Paper's normal clientbound packet flow.

## Expected diagnostics

Paper:

```text
[paper-adapter] mesh command player=HypersMC shard=overworld-main-east command=/pl dispatched=true sender=console-proxy outputMessages=1 elapsed=2ms
```

Gateway:

```text
[gateway] command routed player=HypersMC shard=overworld-main-east command=/pl dispatched=true outputMessages=1
```


> **Superseded implementation note:** v0.1.6 used a custom Bukkit sender that modern Paper could not convert to a native command source. Use the v0.1.7 native sender hotfix described in `COMMAND_OUTPUT_NATIVE_SENDER_HOTFIX.md`.

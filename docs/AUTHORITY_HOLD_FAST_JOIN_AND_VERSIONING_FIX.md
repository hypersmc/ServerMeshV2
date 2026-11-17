# Authority hold fast join, visible terrain, and build versioning

Version: `0.1.2`

## Changes

- ServerMesh now prints its build version at gateway, standalone node, and Paper-adapter startup.
- Maven artifacts are versioned as `0.1.2`; `VERSION`, the root POM, startup logs, and runtime JAR selection all identify the same build.
- Both build scripts run `clean package` and stop if `VERSION` disagrees with the root POM.
- Run scripts resolve the versioned JAR from `VERSION` and refuse to start a missing/stale artifact.
- The hold world is generated once for the full Minestom chunk view distance during gateway startup.
- All held players reuse the same pre-generated hold terrain; held entities are made non-viewable so players do not see one another.
- Initial join no longer generates a view-distance-sized holding world on the login path.
- Removed the raw hold-chunk resend that could leave client rendering out of sync with server collision.
- The exact protected position/no-fallback release behavior remains unchanged.
- Block-coordinate ownership floors decimal coordinates, so positions such as `x=-0.7` correctly resolve to block `-1` and the `west` route.

## Expected startup log

```text
[gateway] ServerMeshV2 build version=0.1.2
[gateway] created authority hold instance ... prewarmedChunks=... relitChunks=... radius=... preloadElapsed=...ms relightElapsed=...ms totalElapsed=...ms
```


## v0.1.2 hold lighting precompute

The hold instance now runs `LightingChunk.relight(...)` across the complete prewarmed view-distance area before the gateway starts accepting players. Minestom can otherwise defer sky/block-light calculation until the first chunk packets are produced during player spawn. That work occurs before the packet that closes the vanilla loading screen and can also leave the first rendered hold chunks without usable lighting.

Startup now logs `prewarmedChunks`, `relitChunks`, `preloadElapsed`, `relightElapsed`, and `totalElapsed` for each hold dimension.

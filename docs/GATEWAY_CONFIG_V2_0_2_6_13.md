# Gateway configuration v2 — practical, grouped JSON (0.2.6.13)

The original Gateway example had **289 flat keys**. Normal operators should
not need to scroll through hundreds of experimental portal preview flags to
find a transport port or a shard. Version 0.2.6.13 adds a **grouped layout**
while keeping the exact same effective Java settings.

## Files

| File | Purpose |
| --- | --- |
| [../configs/gateway.json](../configs/gateway.json) | **Recommended starting point:** 63 explicit options, grouped into clear sections. |
| [../configs/gateway.full-reference.json](../configs/gateway.full-reference.json) | **Reference only:** all 289 settings (including detailed portal masks) with the old example's exact values. Do not copy it over your running config. |
| \`gateway.json\` in your Gateway container | **Actual live config**; never modified by the audit or organized-preview process. |
| \`gateway.json.organized.json\` next to live config | Owner-only proposal that preserves your existing explicit fields and values, including private routes and secrets, if your config is still flat and has no unknown settings. |
| \`gateway.json.migrated.json\` next to live config | Older owner-only defaults audit, retained for compatibility with the earlier migration workflow. |

For a brand-new Gateway directory, ServerMesh also generates a compact
grouped starter with required connection and world settings. It does **not**
automatically create or guess your shard routes or generate TLS certificates;
configure those before admitting players.

**This is strict JSON, not JSONC.** Don't insert \`//\` or \`#\` comments.
Named sections and logical field names replace inline comments.

## The new sections

- **server:** public Minecraft listen address/port, online authentication,
  default mode, spawn coordinates and spawn dimension
- **world:** default logical world dimension, worldProfile identity and
  optional shard-specific first-boot Bootstrap policy
- **routing:** shard routes and bounds, handoff thresholds and recovery wait
- **transport:** internal TCP-only transport, mTLS listener address,
  request/reply timeouts, native binary chunk shared secret and timeout
- **backendPlayers:** real Paper player sessions, inventories, standby
  preparation, handoff, status checks and timeout tuning
- **chunks:** view radius, prewarming and chunk pipeline diagnostics
- **health:** offline/failure thresholds and shard unavailability behavior
- **portals:** Nether/End transfers and startup/cooldown/preload behavior
- **portalPreview:** portal view/rendering, cache, clipping and masking; only
  the common settings are in the recommended example
- **portalProjection:** players/entities visible or interactable through
  portals; detailed projection tuning lives in the reference
- **players:** visibility, safe-join, persistence and state synchronization
- **entities:** entity polling, lifecycle and inter-shard handoff
- **combat:** hit damage/cooldowns, death, fall damage and respawn
- **diagnostics:** optional test report paths and debugging flags

A minimal configuration fragment looks like this:

~~~json
{
  "formatVersion": 2,
  "server": {
    "listenHost": "0.0.0.0",
    "listenPort": 25588,
    "playerAuthenticationMode": "mojang"
  },
  "transport": {
    "nodeTransport": "tcp-only",
    "persistentTransportEnabled": true,
    "persistentTransportHost": "0.0.0.0",
    "persistentTransportPort": 25700,
    "persistentTransportRequestReplyEnabled": true,
    "chunkSnapshotBinaryTransportEnabled": true,
    "nativeChunkTransportSharedSecret": ""
  }
}
~~~

This fragment is illustrative only: it is **not** a production-ready standalone
config because it has no shard routes and the native binary secret is blank.

An omitted setting inherits its exact \`GatewayConfig\` Java default.
**The normal example and full reference are regression-tested to produce
identical effective configs.** For example, the old example's
\`entityStreamIntervalMillis=100\` is intentionally retained in the compact
file because the Java default is 250.

## Upgrading your real Gateway in Pterodactyl

You can leave your existing **flat** live \`gateway.json\` alone while testing;
the Gateway still accepts it. This is the least risky first step.

To switch to the new grouped layout:

1. Back up your live Gateway \`gateway.json\` and both Paper worlds/configs.
2. Run the new Gateway once with the existing **flat** config in a controlled
   session. It audits settings and creates an owner-only
   \`gateway.json.organized.json\` (when no unknown legacy settings are found).
3. Review the organized preview. It contains your **actual routes, bounds,
   world-profile seed policy, ports and credentials**; do not share it publicly.
4. Stop Gateway, compare the preview with the original, save the original
   backup, then copy the reviewed preview to \`gateway.json\`.
5. Restart Gateway. It should parse \`formatVersion=2\` and start with exactly
   the same values. No runtime config auto-rewrite or automatic migration
   happens.

If the live file contains unknown flat keys, the audit warns and does
**not** create an organized preview. Fix or intentionally remove those
unknown keys yourself after confirming what they were used for.
Never assume an old unsupported key has been retained by the application.

**Important:** The earlier \`.migrated.json\` includes missing Java defaults;
the new \`.organized.json\` preserves only the settings you actually supplied.
For an easier everyday config, prefer the latter.

## Safety and strict validation

- Grouped format requires top-level \`"formatVersion": 2\`. An unsupported
  version, unknown section, misspelled field or field in the wrong section
  rejects startup instead of silently ignoring it.
- Flat legacy configs remain supported. They may still warn about
  unrecognized settings; only the grouped layout is strict.
- Each grouped option is written under its **own designated section**.
  For example, \`transport.persistentTransportPort\` is valid, but
  \`server.persistentTransportPort\` is not.
- Existing shard definitions, secrets, world identities, player settings,
  and coordinates are preserved during organizing. Nothing regenerates
  East/West worlds, changes their world seeds or resets their routes.
- Newly generated grouped previews are private files on POSIX filesystems.
  Take care when displaying or exporting private config files via Pterodactyl.

## Transport reminder before 0.2.6.13 testing

The new Gateway uses strict mTLS on the internal mesh transport socket.
A grouped config does not automatically generate valid TLS certificates.
Configure the Gateway and each Paper container as documented in
[\`TCP_ONLY_MTLS_0_2_6_13.md\`](TCP_ONLY_MTLS_0_2_6_13.md) before deploying.

Keep \`world.worldProfile.enabled=false\` for the older East/West pair while
their world seeds differ. This is independent of the grouped config format.

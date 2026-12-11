# 0.2.6.10 — Non-destructive configuration migration previews

Gateway and Paper adapter configuration files are **operator-owned**. New
ServerMesh builds must never silently replace live Pterodactyl network
addresses, player-session settings, shared secrets, shard IDs or bounds.

This release adds a startup **audit and preview**. Your existing server boots
using exactly the same live configuration as before.

## Gateway

If `gateway.json` already exists, startup compares all its fields against
the actual `new GatewayConfig()` defaults from this build, **not** against
`configs/gateway.json` (which is only a repository example).

If a key is absent, Gateway reports the setting names and writes a separate:

```text
gateway.json.migrated.json
```

The preview is the full effective configuration: it merges only **missing**
keys and never changes explicitly supplied values. In particular, it does
not replace `listenPort`, `shards`, nested shard bounds, HTTP endpoints,
TCP secrets, public authentication, or `worldProfile.enabled`. Lists are
atomic/user-owned: Gateway does not invent extra shards or world dimensions.

Unknown settings are retained in the preview and reported by name; runtime
JSON parsing ignores unknown properties. An unknown setting may be a typo
and should be reviewed rather than silently removed.

If the preview already exists, it is **not overwritten**. Remove or rename
only the preview to regenerate a fresh one after modifying live settings.
An unwritable directory logs an audit warning but **cannot prevent startup**.

The existing live `gateway.json` is never rewritten or backed up by this
process because nothing is applied.

## Paper adapters (East, West, Nether)

On enable, Paper compares the plugin's real
`plugins/ServerMeshPaperAdapter/config.yml` to the `config.yml` bundled
inside the running adapter JAR. Missing YAML leaf keys are inserted into a
**separate preview**:

```text
plugins/ServerMeshPaperAdapter/config.migrated.yml
```

Explicit live values, including `shardId`, `bounds`, `controlPort`,
`backendPlayerSessions`, `persistentTransport.gatewayHost`, and
`nativeChunkTransport.sharedSecret`, are preserved. Unknown keys are
retained. The preview may reformat YAML comments because Bukkit's
YAML serializer creates it; live `config.yml` is untouched.

The live Paper configuration still uses its normal Bukkit defaults when
fields are missing. This audit changes neither world generation nor running
Minecraft version.

## Deployment steps

1. Deploy matching **0.2.6.10** Gateway and Paper adapter JARs.
2. Restart. Look for `[gateway] config audit` and Paper's `config audit`
   notices in each Pterodactyl console.
3. Inspect `gateway.json.migrated.json` and each
   `plugins/ServerMeshPaperAdapter/config.migrated.yml`.
4. Compare carefully against the originals, and keep a private backup before
   deciding whether to replace the original manually.
5. **Never post a full migrated config containing a transport shared secret.**
   The migration previews contain those live values and should remain private.
   On POSIX systems new preview files are created owner-read/write only.
6. Only apply the preview after verifying shard IDs, endpoints, all Pterodactyl
   ports, gateway public authentication, overlap bounds, and matching transport
   secrets. Restart after a deliberate edit; previews do not activate settings.
7. Leave `worldProfile.enabled=false` until existing seed differences are
   resolved and expected per-dimension identities are populated.

## Current test deployment facts

The recent console logs identify Gateway port **25588**, persistent/native
transport **25700**, West's adapter control port **25711**, and East's adapter
control port **25712**. They are observations, not a substitute for the actual
private configuration files. **Do not copy the repository sample port 25565
or sample shard endpoints over the live Pterodactyl values.**

West and East currently report **different loaded world seeds**.
Configuration migration cannot rewrite already-generated terrain. The new
World Profile gate will reject a seed mismatch if enforcement is enabled.

## Scope

This is configuration drift detection and non-destructive migration **preview**,
not a hands-off rewrite of Pterodactyl config files or an automatic server
reconfiguration. It deliberately does not enable new experimental transport
features, grant node trust or change Minecraft compatibility policies.

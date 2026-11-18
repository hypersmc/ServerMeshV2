# ServerMesh 0.2.6.9 — World profiles and Minecraft version admission

ServerMesh's logical world now has an **optional central, read-only admission
contract**. Once enabled, Gateway requires the *observed loaded world* of every
Paper shard to match the expected Minecraft version and world-generation identity
before that shard may become ONLINE, accept movement, or own gameplay authority.

No existing world data, `level.dat`, `server.properties`, or chunk is rewritten.
A mismatch **rejects the shard**; it never silently changes a seed or regenerates terrain.

## Data reported by the Paper adapter

On the Bukkit server thread, Paper captures and periodically refreshes:

- `Bukkit.getMinecraftVersion()` (actual running Minecraft version)
- `World.getSeed()` (actual loaded world seed, **not** server.properties)
- the configured dimension and real Bukkit environment
- world minimum and maximum build height
- the actual custom `ChunkGenerator` class, or `vanilla` when none is present
- sorted enabled datapack **names** as reported by the Paper datapack manager

This immutable `worldIdentity` is attached to the existing persistent TCP
`STATUS` heartbeat. The demo node and older adapters report no identity and
will be rejected **only when enforcement is enabled**. No extra HTTP call or
new Pterodactyl port is required.

Look for this line in each Paper adapter log before configuring enforcement:

```text
[paper-adapter] loaded world identity shard=... version=1.21.7 dimension=minecraft:overworld environment=NORMAL seed=... buildHeight=-64..320 generator=vanilla datapacks=[...]
```

## Gateway configuration

`configs/gateway.json` ships with `worldProfile.enabled=false`, so it
does **not** alter current-world admission when first upgrading to 0.2.6.9.

For a typical vanilla Overworld with a **sample seed**, this is the expected
structure. Replace the seed and entire datapack list using the Paper logs.

```json
{
  "worldProfile": {
    "enabled": true,
    "profileId": "main-world",
    "revision": "r1",
    "minecraftVersion": "1.21.7",
    "dimensions": [
      {
        "dimension": "minecraft:overworld",
        "seed": 123456789,
        "environment": "NORMAL",
        "minY": -64,
        "maxY": 320,
        "generator": "vanilla",
        "enabledDatapacks": ["vanilla"]
      }
    ]
  }
}
```

Every dimension referenced by a configured shard route must have an entry.
For `minecraft:the_nether` use `environment: "NETHER"`; for
`minecraft:the_end` use `environment: "THE_END"`. **Do not assume** those
dimension seeds or enabled datapack lists match the Overworld: read each
target shard's actual loaded-world identity.

The profile revision is an **operator-controlled label** for an approved world
configuration. Keep previous versions in source control; increment the revision
when worldgen settings/datapacks are intentionally changed. A revision alone is
not proof that old chunk data was generated under that revision.

## Fail-closed behavior

- Gateway refuses to start if enforcement is enabled without a complete,
  unambiguous profile, or if its own Minestom Minecraft version disagrees.
- Missing, stale, or disconnected persistent `STATUS` means **unavailable**.
  An HTTP `/health` response is **not sufficient**.
- A mismatched loaded version, seed, environment, height, generator or enabled
  datapack name set is immediately rejected at the next health check.
- Movement/authority checks also reject incompatibility synchronously, even
  before the scheduled health poll updates the shard state.
- Previously ONLINE mismatched shards follow the existing OFFLINE/recovery
  guardrails. No automatic in-place world fixes or Minecraft upgrades.
- Gateway logs `worldProfile REJECT` with the mismatched field and stops
  repeating identical rejection logs. It logs `worldProfile ACCEPT` when the
  identity becomes valid again.

## Safe rollout

1. Upgrade **Gateway and every Paper adapter** to matching 0.2.6.9 builds.
2. Leave `worldProfile.enabled=false`, restart, and record each shard's
   `loaded world identity` log line. Check backups of all world folders.
3. Enter the *actual* seed, environment, bounds, generator class and datapack
   names for every dimension, set the expected Minecraft version, then enable.
4. Restart the Gateway. Confirm each shard becomes ONLINE; deliberately alter
   the expected seed/version in a test environment and verify rejection.
5. Revert `enabled=false` only for controlled rollback after verifying the
   consequences. Never edit a saved world's seed as a shortcut.

## Scope and limitations

This is **version/identity admission**, not seed synchronization or automatic
provisioning. Same seed and version do **not** guarantee identical previously
generated terrain. The Bukkit API cannot reliably attest every vanilla
worldgen registry setting from the loaded world, and datapack **names alone do
not prove identical datapack contents**. Custom generator plugins can also have
different implementations despite the same class name.

Future steps should include cryptographically hashed datapack/worldgen manifests,
historical profile revisions for already-generated chunks, and optional
boundary-chunk continuity checks before newly provisioned shards become live.

**Network trust:** the existing JSON-lines STATUS control connection is not
cryptographically authenticated. Restrict port 25700 and private Paper node
access to trusted mesh networks; the authenticated native binary chunk socket
does not itself authenticate JSON-lines STATUS. Do not treat this feature as
secure remote-node attestation until the control channel also authenticates.

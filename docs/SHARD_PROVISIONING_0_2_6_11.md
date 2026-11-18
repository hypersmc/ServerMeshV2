# ServerMesh 0.2.6.11 — Safe world provisioning and compatibility states

This milestone adds an **explicit, offline, first-boot initializer** for a new
vanilla Overworld Paper shard and clearer World Profile admission diagnostics.

## Why this is a pre-start tool, not a live Gateway command

Paper loads server.properties and world level.dat **before** enabling ordinary
plugins. A running Gateway cannot safely change an already-loaded world's
seed or Minecraft version. It also cannot reach or change the filesystem of
an offline Paper shard via the normal persistent TCP channel.

The provisioner therefore runs once, **while the new Paper server is stopped
and before the first world directory is created**. It reads the approved
worldProfile definition, writes the intended numeric level-seed, and records
what it staged. The existing Gateway worldProfile guard separately verifies
what Paper **actually loads** before the shard can be admitted.

This is controlled provisioning, not automatic live world rewriting or world
file replication.

## What is supported in this version

- A **new** Paper 1.21.7 **Overworld**, normal generation, vanilla ChunkGenerator,
  build height -64..320
- A 64-bit numeric seed from Gateway's worldProfile for that dimension
- Expected built-in Paper/vanilla datapack names: vanilla, paper, file/bukkit
- A configured Paper shardId and dimension matching exactly one Gateway route
- A pre-existing server.properties file with matching level-name,
  online-mode=false and default vanilla worldgen settings
- Dry-run by default. Opt-in --apply creates a **backup**, writes
  server.properties atomically and creates .servermesh-provision.json
- Refuses to touch ANY existing world folder, even an empty one
- Does not change your TCP, HTTP, port, authentication or shard-bounds settings
- Does not start Paper, load chunks, create/modify level.dat, add datapacks,
  install Paper, update Minecraft or enable worldProfile enforcement

**Not yet automated:** Nether/End or custom dimensions, custom chunk generator
plugins, non-standard datapack distributions, modded worldgen, copying existing
worlds, and continuity/historical chunk verification. Those require separate
generation profiles and controlled provisioning flows.

## Preparation

1. Choose a canonical world profile. **East and West currently use different
   loaded seeds.** Decide which existing terrain to preserve and back it up.
   Do not edit existing worlds simply to force their seeds to agree.
2. In a **private/sanitized** copy of Gateway gateway.json, configure
   worldProfile.minecraftVersion, profileId, revision and the correct
   worldProfile.dimensions entry including actual seed, dimension, environment,
   minY/maxY, generator and enabledDatapacks.
   Keep worldProfile.enabled=false while you're preparing shards if the running
   mesh still contains incompatible worlds.
3. Ensure the desired shardId and dimension are present in that JSON file's
   shards array with the correct target endpoint and bounds. You can make a
   **minimal sanitized gateway JSON** containing only shards and worldProfile;
   the provisioning tool does not need any shared transport secrets.
4. Prepare an **entirely new Paper server directory**. Its
   plugins/ServerMeshPaperAdapter/config.yml needs explicit shardId, dimension
   and world entries (the matching adapter file is not auto-created before
   first world generation). Set its network ports/host to your Pterodactyl
   allocations. Configure the private Paper listener offline mode; keep the
   Paper port firewalled and let the public Gateway authenticate players.
5. Ensure a server.properties file is already present with
   online-mode=false, level-name matching the adapter's world field, and
   vanilla generation settings. **Do not start Paper yet.**

## Dry-run and stage

Run on any machine with **Java 21+**, access to both config files and the
new Paper server directory, and a copy of the 0.2.6.11 deployment Gateway JAR.
For Pterodactyl installations, this may mean running against files on a
trusted mounted volume or locally staging the new server directory before
uploading it through SFTP/File Manager. Do not upload your real Gateway JSON
with TCP secrets into the Paper server's public files.

First, dry run:

~~~bash
java -cp servermesh-gateway.jar \
  com.servermesh.gateway.provision.PaperShardProvisioner \
  --gateway-config ./gateway-provision.json \
  --paper-dir ./new-paper
~~~

When it reports READY, **confirm the Paper process is stopped**, then use:

~~~bash
java -cp servermesh-gateway.jar \
  com.servermesh.gateway.provision.PaperShardProvisioner \
  --gateway-config ./gateway-provision.json \
  --paper-dir ./new-paper --apply
~~~

Optional: --paper-config /path/to/config.yml overrides the default
new-paper/plugins/ServerMeshPaperAdapter/config.yml location.

The tool creates:

- server.properties with level-seed set to the exact decimal profile seed
- server.properties.before-servermesh-provision as the original backup
- .servermesh-provision.json with shard, world, profile revision, version,
  seed and pack names (no networking secrets)

It never silently overwrites an existing manifest or backup and refuses if
world, world_nether or world_the_end already exists. This is intentionally
strict even when the directory appears empty: don't risk partial old-world data.

If an atomic update is unavailable or a file cannot be written, staging fails.
The backup remains available for manual recovery.

## Validation after first boot

1. Start the new Paper shard using the intended **actual Minecraft 1.21.7**
   Paper JAR. The provisioner verifies compatibility with the Gateway build,
   but it **cannot verify which Paper binary Pterodactyl will start**.
2. Read Paper's logged loaded world identity. Check real loaded seed, version,
   dimensions, height, generator and enabled datapack names.
3. Once **all** shards belonging to the same mesh dimension match and every
   profile entry is complete, enable worldProfile in the actual Gateway config.
   Restart Gateway. The existing health gate rejects incompatible shards even
   if their HTTP health returns OK.
4. Use /servermesh world in-game. Each shard reports one of:
   - disabled — worldProfile enforcement is off
   - unverified — no fresh identity STATUS / disconnected / old adapter
   - compatible — observed identity matches the expected profile
   - mismatched — version, seed, generator, build height, dimension, or
     enabled datapack **names** differ

The command deliberately omits seeds and private endpoint addresses. Gateway
console logs provide the precise rejection reason for administrators.

## Safety and limitations

- A matching seed is **not** proof that existing chunks are generated the same.
  World-profile revision labels do not prove old-terrain history or physical
  continuity at shard boundaries.
- The initializer does not install/verify datapack bytes, paper plugins, the
  Paper JAR, or the actual worldgen implementation. The admission gate checks
  observed metadata and names only, not cryptographic file hashes.
- The control STATUS socket is restricted-network trust, not authenticated
  attestation. Protect port 25700 and private Paper backend ports.
- Use **new directories** for test shards. Keep East and West backups untouched
  until you select and verify your canonical world.
- Running a provisioner before Paper starts is still an **operator step**.
  Future Pterodactyl egg/prelaunch integration can invoke this same logic,
  but no automatic shell/startup hook is installed in this milestone.

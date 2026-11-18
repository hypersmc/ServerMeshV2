# ServerMesh 0.2.6.12 — Container Bootstrap

ServerMesh Bootstrap is a **standalone Java launcher JAR** for Paper containers.
It fetches a **shard-scoped, HMAC-authenticated** world profile from the Gateway
on the same private TCP port already used by native chunk data and persistent
status (default `25700`), prepares a genuinely new world *before Paper starts*,
and then launches the real Paper JVM with inherited console I/O and forwarded
shutdown handling.

**No test servers need to run on your PC.** Pterodactyl, Docker Compose,
Kubernetes and conventional Linux hosts can all run this launcher in their
existing Java-capable containers. It requires **one-time startup/entrypoint
configuration**, not manual provisioning on every restart.

## Important limitations

- 0.2.6.12 automatically initializes **new vanilla 1.21.7 Overworld shards**
  using an approved numeric world seed. Other dimensions, custom worldgen and
  custom datapacks must be provisioned separately.
- It **never changes existing world directories** or any `level.dat` file.
  An existing world without a Bootstrap manifest is rejected by default.
  An explicit `--allow-unmanaged-existing` override starts it *without*
  modifying any files; Gateway must validate the loaded world before allowing
  authority.
- Paper must have the **ServerMeshPaperAdapter plugin config.yml present**
  with matching `shardId`, `dimension` and `world`. Bootstrap does not
  invent firewall or private backend endpoint configuration.
- A new Paper server may have no `server.properties`. If absent, Bootstrap
  can generate a minimal one using `--paper-port` (or the Pterodactyl
  `SERVER_PORT` environment variable), with private `online-mode=false`,
  explicit seed and vanilla world generation. If it exists, custom fields
  remain untouched and incompatible worldgen settings cause refusal.
- The launcher does not install or validate the actual Paper JAR version
  before the first start. It reads the expected Minecraft version from the
  authenticated Gateway profile; the existing Paper adapter reports its
  **actual** Minecraft version to Gateway after it starts. Do not substitute
  another Paper JAR expecting Bootstrap to automatically upgrade or verify it.
- Global admission `worldProfile.enabled` can remain **false** while East/West
  have different seeds. **Each shard explicitly enrolled in
  `worldProfile.bootstrap.shardSecrets` is still checked fail-closed** against
  its central identity. Other, unenrolled shards keep their legacy admission
  behavior. A successful bootstrap fetch never itself admits a shard.
- The profile connection uses **mutual HMAC authentication, not TLS**.
  Profile bytes travel in cleartext. Expose TCP 25700 **only on trusted private
  networking**; never route it as an unauthenticated public service.
  The separate JSONL node control channel is still not cryptographically
  authenticated.

## Gateway: enable narrowly scoped profile delivery

Add a complete central profile, with one entry per dimension as appropriate.
The example seed below is **illustrative only**. Use the chosen canonical seed,
not an arbitrary value already present on a different shard.

```json
{
  "worldProfile": {
    "enabled": false,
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
        "enabledDatapacks": ["file/bukkit", "paper", "vanilla"]
      }
    ],
    "bootstrap": {
      "enabled": true,
      "shardSecrets": {
        "overworld-main-test": ""
      }
    }
  }
}
```

This is a **section of gateway.json**: retain the rest of your existing config,
especially `shards`, Pterodactyl endpoint addresses, persistent transport
settings and private shared secrets. The Gateway must already have a route
for `overworld-main-test`. The empty example value is intentionally invalid; generate a unique 32-byte
random per-shard secret using `openssl rand -hex 32`.
**Do not commit it.** Keep it in the private Gateway configuration. The launcher
reads its matching secret only from an environment variable, never from command
arguments or a copied Gateway JSON file.

The Gateway validates all configured bootstrap entries before binding its
private listener. A new shard added to the map without a matching route
causes a clear startup error rather than silently exporting an arbitrary
world profile. The selected route/dimension must be an Overworld route.

## Pterodactyl: one-time startup configuration

Put `servermesh-bootstrap.jar`, the matching Paper `server.jar`, and the
Paper adapter in the **new** Paper container's files. Before first boot,
create `plugins/ServerMeshPaperAdapter/config.yml` with the unique shardId,
`dimension: minecraft:overworld`, `world: world`, correct `bounds`,
private control endpoint and persistent transport host `172.20.0.1:25700`
(or whatever your own private address actually is).

Set **SERVERMESH_BOOTSTRAP_SECRET** as a private Pterodactyl environment/startup
variable for this container, equal to its Gateway shardSecrets entry.

Replace the Paper start command **once** with a wrapper equivalent to:

```bash
java -jar servermesh-bootstrap.jar \
  --gateway-host 172.20.0.1 --gateway-port 25700 \
  --shard-id overworld-main-test --paper-jar server.jar \
  --paper-port 25703 \
  -- -Xms2G -XX:MaxRAMPercentage=85.0 -Dterminal.jline=false -Dterminal.ansi=true
```

The flags after `--` go to the real **Paper JVM**, not Bootstrap. Use your
allocated Paper server port and Pterodactyl memory settings instead of the
illustrative values. The Bootstrap JVM itself stays small; reserve memory
for both processes. For containers that provide `SERVER_PORT`, you can omit
`--paper-port` entirely.

The launcher:
1. Connects to Gateway's existing port and authenticates with a **per-shard
   challenge-response**. It does not fetch Gateway's complete config.
2. Checks adapter config, exact shard ID, dimension, world type, existing
   world folders, profile, and `server.properties`.
3. If the world is genuinely new, writes `server.properties` **atomically**
   with the approved seed; if an old properties file was present, writes an
   owner-only backup. Creates `.servermesh-provision.json`.
4. Starts `java ... -jar server.jar` as a child with inherited console I/O;
   forwards exit status and attempts to stop Paper gracefully on shutdown.
5. On subsequent restarts, verifies the provisioning manifest and seed,
   **does not regenerate terrain**, and starts the same Paper JAR normally.

A failed authentication, missing Gateway, unexpected profile change, world
folder conflict, partial prior provisioning, changed settings during staging,
or permission error **prevents Paper startup** rather than falling back to an
unverified seed. A stopped Gateway may therefore block fresh starts until
it returns: this is deliberate fail-closed behavior.

To inspect without starting Paper, add `--dry-run` to the Bootstrap
arguments **before** `--`. It still contacts Gateway but makes no file edits.

## Existing East and West worlds

**Do not replace their Pterodactyl startup commands yet.** Both already have
saved worlds created using different seeds:

- West: `-7668965702420534725`
- East: `-5003028463975071187`

These must not be silently re-seeded. Keep world-profile admission disabled
until you choose a canonical world and run a controlled backup/migration.
Bootstrap is intended to be tested first using a **separate, fresh container**
on the server and a new shard route. Do not recreate East/West as a quick test.

## Docker Compose / other container schedulers

Use the same launcher JAR as the container entrypoint. Inject a per-shard
secret through your orchestrator's secret mechanism, give it the appropriate
private Gateway endpoint, and mount persistent Paper data at the working
directory. Do not deploy the Gateway secret map into individual shards.

On Kubernetes, either run Bootstrap as the main process wrapping Paper
(as in Pterodactyl) or use an equivalent explicit pre-start stage and
process supervisor. Ensure the container allows enough termination grace
for Paper to save data. Do not rely on the current implementation to
automatically update container images or schedule new pods.

## Proof of compatibility

After the first successful Paper boot, inspect:

```text
[paper-adapter] loaded world identity shard=... version=1.21.7 ... seed=...
[gateway] persistent node connected: shard=...
```

Gateway's `/servermesh world` reports `compatible`, `unverified`, or
`mismatched` for the **enrolled test shard**, while unenrolled East/West
continue reporting `disabled` until global enforcement is enabled. Once
all existing shards and dimensions match, enable global profile admission.
Deliberately test a seed mismatch on a **separate disposable test shard**
to verify rejection. Keep the current draft PR unmerged until this live
test succeeds.

**Current scope:** startup wrapper plus signed profile fetch and safe
first-boot initialization. Automatic deployment of Paper JARs, advanced
worldgen/datapack hashes, in-place migrations of existing worlds, and
orchestrator-specific server creation are not included.

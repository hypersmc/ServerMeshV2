# ServerMesh Paper Adapter Spike

This module is the first Paper-backed implementation of the ServerMesh node contract.

It is **not** full Bukkit/Paper plugin compatibility yet. The public Minecraft client
still connects only to the ServerMesh gateway. v0.2.0 introduced a private,
ticketed backend connection so Paper exposes a genuine `CraftPlayer` for the gateway
user. v0.2.1.1 additionally relays Paper teleports, health/food, game mode, flight abilities,
and velocity to the public client. v0.2.2 can admit a frozen standby CraftPlayer before a
same-dimension authority crossing and activate it only after the target shard becomes authoritative.
v0.2.3 additionally allows standard Paper-owned inventory screens to be displayed and operated
through the public gateway client while Paper remains the menu authority. v0.2.4 extends that
authority to the ordinary player inventory, selected hotbar slot, armour, offhand, cursor, and
Paper-to-Paper inventory transfer during prepared handoff.
Commands therefore execute with `sender instanceof Player`. Gameplay actions
such as block place/break still use the semantic ServerMesh routes and do not yet enter
Paper through the backend player's normal packet pipeline.

What this spike proves:

```text
ServerMesh Gateway
  -> same MeshNodeClient / HTTP JSON node contract
  -> Paper plugin running inside a Paper server
  -> Paper world chunks are streamed to the gateway
  -> gateway block changes mutate the Paper world
  -> Paper entities can be streamed/interacted with semantically
  -> player authority/shadow/debug endpoints work on Paper too
  -> a real backend Bukkit Player can exist for the authoritative gateway player
```

## Build

From the project root:

```bash
mvn package
```

If the default Paper API version is not available for your local Paper version, override it:

```bash
mvn package -Dpaper.version=1.21.4-R0.1-SNAPSHOT
```

The shaded plugin jar will be in:

```text
servermesh-node-paper-adapter/target/servermesh-node-paper-adapter-0.2.4.jar
```

## Run as east shard

1. Start your Paper server once so it creates `plugins/ServerMeshPaperAdapter/config.yml`.
2. Stop Paper.
3. Edit the config to match the gateway's east endpoint:

```yaml
shardId: east
host: 127.0.0.1
controlPort: 25611
world: world
bounds:
  minX: 0
  maxX: 30000000
  minZ: -30000000
  maxZ: 30000000
```

4. Start:

```text
west = current servermesh-node demo process on 25610
east = Paper server with this adapter on 25611
gateway = servermesh-gateway on 25565
```

You should be able to join the gateway and see west terrain from the demo node and east terrain from the Paper world.

## Real backend Paper player and command routing

v0.2.0 requests a short-lived login ticket and opens a private Minecraft connection
from the gateway to the authoritative Paper server. During Paper pre-login, the adapter
replaces the synthetic ticket identity with the real UUID, username, and skin. Paper
then creates its normal Bukkit `Player`.

The Paper Minecraft port must be private and configured with:

```properties
online-mode=false
enforce-secure-profile=false
```

Also disable the per-IP connection throttle on the private backend because all
synthetic sessions usually originate from the gateway address:

```yaml
# bukkit.yml
settings:
  connection-throttle: -1
```

Velocity modern forwarding must be disabled for this direct private connection in
v0.2.0.

The public gateway remains the only public/authenticated entry point. See
`../docs/REAL_PAPER_PLAYER_PROOF_OF_CONCEPT.md` for the network model and full test
procedure.

Once the gateway verifies `Bukkit.getPlayer(uuid)`, non-gateway commands are sent over
the private player session and execute as the real player. Test with:

```text
/servermeshbackend
```

During startup, ticket failure, or before verification, the v0.1.7 console-backed
command bridge remains available for its explicit allowlist. This is a fallback, not
the intended final command path.

## Prepared backend handoff

v0.2.2 allows the gateway to call `/player/prepareImport` and then open a backend
login ticket with `standby=true` before authority changes. The resulting player is a
real online CraftPlayer but is invulnerable, non-collidable, excluded from semantic
state mirroring, and receives no gateway commands or movement. After normal authority
promotion, `/player/backend/activate` applies the final snapshot and makes that session
the active mirror. Activation is idempotent so persistent-transport fallback cannot
promote the same session twice.

A standby player still participates in the normal Paper join/quit lifecycle and may be
visible to plugins or `/list` on that individual shard. Eliminating that compatibility
side effect requires a deeper Paper integration and is not claimed by this proof.

## Important limitations

### Normal Bukkit block events are not routed through the real player yet

Paper now has a genuine backend `Player`, but gateway block actions still travel through
the existing semantic mutation endpoint. The adapter currently fires this custom event
for those actions instead:

```java
com.servermesh.paper.event.ServerMeshBlockMutationEvent
```

A Paper plugin can listen to this event and cancel gateway-originated block mutations, but existing Bukkit plugins that only listen to `BlockPlaceEvent`/`BlockBreakEvent` will not see these mutations yet.

The next gameplay-authority milestone will forward appropriate action packets through
the real backend session so Paper can apply native vanilla logic and fire ordinary
Bukkit events without changes to external plugins.

### Chunk snapshots are semantic and simple

The adapter serializes non-air blocks from `snapshotMinY..snapshotMaxY`. This is good enough for a spike, but not a final chunk streaming format.

### Paper entities are exposed semantically

Native Paper entities are streamed as mesh entities using IDs like:

```text
paper:<bukkit-entity-uuid>
```

Imported mesh entities are mapped to newly-spawned Paper entities, but the exact UUID cannot remain stable because Bukkit controls entity UUIDs.

## Paper world streaming notes

For normal generated worlds, use automatic height detection:

```yaml
snapshotMinY: auto
snapshotMaxY: auto
```

The adapter will clamp to the Paper world's real height range. On modern worlds this is usually `-64..319`.

Full-height snapshots are expensive, so this build adds an adapter-side chunk snapshot cache:

```yaml
chunkSnapshotCache:
  enabled: true
  ttlMillis: 30000
  maxEntries: 768
  buildDuringPrewarm: false
```

The cache is dirtied by Paper block place/break/entity-block-change events and by ServerMesh `/block/mutate` calls. Check `/health` for `chunkCacheEntries`, `chunkCacheHits`, `chunkCacheMisses`, and `chunkCacheDirtyInvalidations`.

Useful command while testing:

```text
/servermeshpaper clearcache
```

This clears adapter-side chunk snapshots without restarting Paper.


## Block-state test harness

The adapter includes a quick stateful-block platform generator:

```text
/servermeshpaper testblocks [x y z]
/servermeshpaper testblocks clear [x y z]
```

Use it to verify doors, trapdoors, gates, slabs, stairs, logs, levers, buttons, beds, tall plants, signs, and waterlogged blocks through gateway streaming and after Paper/gateway restarts. See `docs/BLOCK_STATE_TEST_HARNESS.md`.

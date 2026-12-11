# ServerMesh V2 Prototype

This is a clean V2 prototype for the Star-Citizen-style **seamless streaming** idea.

It intentionally does **not** use normal proxy player transfers or raw packet splicing.

Starting with v0.2.0, the gateway may open one **private compatibility connection** to
the current authoritative Paper shard so Paper can construct a genuine Bukkit
`Player`. That connection is not used as a source of raw chunks/entities for injection;
the semantic ServerMesh authority and streaming model remains unchanged.

## Core idea

```text
Minecraft client
      |
      | one normal client connection
      v
ServerMesh Gateway (Minestom)
      |
      | semantic mesh control/data protocol
      +---------------------------> shard nodes
      |
      | one private ticketed player session to current Paper authority
      v
real Paper ServerPlayer / CraftPlayer
```

The gateway is the only thing the real Minecraft client connects to. Shard nodes are data/simulation providers. The gateway requests chunk snapshots from the shard that owns each region, turns those snapshots into the actual Minestom world/chunk stream, and routes player authority updates to the owning shard.

## What the current version proves

- One continuous public client session.
- No Velocity/Bungee `connect()` transfer.
- No raw backend packet injection into the public session.
- One genuine private Paper player on the authoritative Paper shard.
- A verified standby CraftPlayer can be prepared on the predicted target shard before a border crossing.
- `Bukkit.getPlayer(uuid)` and `sender instanceof Player` work for the backend session.
- Paper-originated teleports, health/food, game mode, flight abilities, velocity, menus, player inventory, XP, effects, attributes, metadata, cooldowns, statistics, death, and respawn are relayed to the public player.
- The gateway streams chunks from different shards into one world.
- Walking across `x = 0` changes shard authority internally.
- The west side is grass; the east side is sand, so the region boundary is visible.

## What this version does not do yet

This is still a first prototype, not a full production mesh:

- Shard nodes currently generate simple semantic chunk snapshots instead of running a full world simulation.
- Entity streaming and first-pass entity interaction routing are implemented for demo entities.
- Block place/break routing is implemented for basic blocks.
- First-pass player health/food/alive state authority is implemented on shards.
- Player input is forwarded as pose frames, while player-vs-player attacks now route to the target player's authority shard.
- Shard health detection now exists, but recovery is still prototype-level.
- Paper owns standard menus and, from v0.2.4, the ordinary hotbar/main inventory, armour, offhand, cursor, selected slot, and Paper item metadata. Merchant trades and books remain later work.
- Same-dimension death respawn can target a bed or configured spawn on either the current shard or another shard. Same-shard correction uses an authoritative Paper API teleport; cross-shard correction uses a prepared Paper-to-Paper respawn transfer. Cross-dimension plugin teleports and respawns remain later handoff work.
- Prepared handoff currently covers ordinary movement across configured same-dimension shard borders; abrupt teleports may use the reactive fallback.
- The control protocol is simple HTTP/JSON for iteration speed. Later this should become Netty/gRPC/WebSocket with request ids, backpressure, and reliable handoff state.

## Modules

```text
servermesh-common   Shared records and mesh protocol DTOs
servermesh-node     Shard data/authority node
servermesh-gateway  Player-facing Minestom gateway
configs             Example two-shard static mesh config
scripts             Build/run helpers
```

## v0.2.0 real Paper player proof of concept

The gateway now uses MCProtocolLib for a private backend login to the current Paper
authority. Paper replaces a one-use synthetic login profile with the real gateway UUID,
username, and skin during pre-login, then creates its normal `CraftPlayer`.

See [`docs/REAL_PAPER_PLAYER_PROOF_OF_CONCEPT.md`](docs/REAL_PAPER_PLAYER_PROOF_OF_CONCEPT.md)
for required Paper settings, the per-shard capability list, security boundaries,
runtime tests, and current limitations.

## v0.2.1.1 Paper control and player-state relay

The verified real Paper player can now control the public gateway player for same-dimension
teleports, health/food updates, game mode, flight abilities, and velocity. Frontend flight
toggles are sent back to Paper, and a movement barrier prevents stale pre-teleport coordinates
from immediately undoing plugin teleports or triggering Paper's moved-wrongly protection.

The Paper adapter mirrors the real `CraftPlayer` into the existing semantic authority record,
so legacy state polling and custom regeneration no longer race the verified backend player.
Paper-owned menus were deliberately deferred from this milestone and are introduced in v0.2.3.

See [`docs/REAL_PAPER_PLAYER_CONTROL_STATE_RELAY.md`](docs/REAL_PAPER_PLAYER_CONTROL_STATE_RELAY.md).

The `0.2.1.1` hotfix also aligns the velocity relay with the scalar motion accessors in the pinned MCProtocolLib `1.21.7-1` dependency. See [`docs/MCPROTOCOLLIB_MOTION_ACCESSOR_COMPILE_HOTFIX.md`](docs/MCPROTOCOLLIB_MOTION_ACCESSOR_COMPILE_HOTFIX.md).

## v0.2.2 prepared real-player handoff

The gateway now predicts the next same-dimension shard from the player's movement direction and opens a frozen, verified standby CraftPlayer before the authority boundary is crossed. The current Paper player remains active until the target session has completed login, Paper has verified the genuine Bukkit player, semantic authority has moved, and the target adapter accepts an explicit activation request. Only then does the gateway switch control and close the old backend connection.

The reactive login path remains as a fallback when the player crosses too quickly, the target cannot be predicted, or the prepared session fails. Border preconnection has idle/release cleanup and uses the authority router's existing handoff cooldown to avoid repeated login churn near the boundary.

See [`docs/PREPARED_REAL_PLAYER_HANDOFF.md`](docs/PREPARED_REAL_PLAYER_HANDOFF.md).

## v0.2.3 Paper-owned GUI and container relay

Standard inventory screens opened by the active real Paper player are now transported to the
public gateway client without recreating the menu in Minestom. Paper remains authoritative for
the container ID, state ID, slots, cursor item, properties, recipes, button actions, rename input,
click validation, Bukkit inventory events, and resulting contents.

The bridge re-encodes packet payloads through the pinned MCProtocolLib and Minestom 1.21.7
serializers. This preserves full item data-component patches and the hashed changed-slot state
used by modern container clicks. The gateway cancels matching local Minestom inventory handling
and routes those packets only to the active authority session. Open Paper menus are closed safely
before a shard handoff or backend disconnect.

Primary runtime targets are `/workbench`, `/enderchest`, `/anvil`, and ordinary chest-style GUI
plugins. Merchant trading, editable books, and complete Paper ownership of the normal player
inventory remain outside this milestone.

See [`docs/PAPER_OWNED_CONTAINER_RELAY.md`](docs/PAPER_OWNED_CONTAINER_RELAY.md).



## v0.2.5.4 same-shard Paper bed respawn correction

- Gateway-resolved bed/configured spawn is now authoritative for both same-shard and cross-shard respawn.
- Same-shard Paper world-spawn fallback is acknowledged privately, then the real CraftPlayer and public client are moved to the validated mesh respawn position.
- Respawn authority, movement barrier state, and persistence routing are committed at that final position.

## v0.2.5.3 cross-shard Paper respawn correction

The gateway's persisted bed resolver now decides whether death respawn remains on the current Paper shard or requires a prepared Paper-to-Paper respawn transfer. For a bed or configured spawn owned by another shard, the public connection respawns at the validated mesh position, the source CraftPlayer completes its native Paper respawn privately, and its post-respawn inventory/lifecycle state is applied while activating a real standby CraftPlayer on the owning shard. The source shard's local fallback teleport is acknowledged but cannot overwrite the mesh bed position.

The simulation-era dead-player freeze is bypassed and cleared whenever a verified Paper lifecycle session owns the player, preventing a stale `lastAlive` flag from leaving a full-health client stuck behind `ServerMesh player dead: respawn to continue`. Reactive authority candidates are also clamped inside their target shard bounds before Paper login. While the bed-shard CraftPlayer is preparing, frontend movement is held so ordinary border routing cannot race the respawn transaction; source-settled transfers receive an extended preparation timeout, and standby login bootstraps nonzero health before its first Paper teleport.

See [`docs/PAPER_CROSS_SHARD_RESPAWN_FIX.md`](docs/PAPER_CROSS_SHARD_RESPAWN_FIX.md).

## v0.2.5.2 respawn compile compatibility correction

v0.2.5.2 removes a direct reference to Minestom's optional `REQUEST_GAMERULE_VALUES` enum constant. The pinned Minestom dependency used by this project only exposes `PERFORM_RESPAWN` and `REQUEST_STATS`, so the command mapper now uses an explicit default branch for unsupported/newer actions. The Paper mapping remains `PERFORM_RESPAWN -> RESPAWN` and `REQUEST_STATS -> STATS`.

## v0.2.5.1 Paper-owned effects, XP, attributes, and lifecycle

v0.2.5.1 fixes the native respawn command bridge for the pinned MCProtocolLib 1.21.7-1 API. Minestom's `PERFORM_RESPAWN` / `REQUEST_STATS` actions are mapped explicitly to MCProtocolLib's `RESPAWN` / `STATS` commands. Respawn is claimed before sending, repeated requests are consumed, and a failed Paper send no longer falls through to a local-only Minestom respawn.

The active real Paper player now owns experience, potion effects, attribute base values and keyed
plugin modifiers, absorption/self metadata, cooldowns, fire/air/fall/portal state, respawn location,
statistics, and alive/dead lifecycle state. Paper packets update the public client immediately.

Prepared handoff captures a Paper lifecycle snapshot when standby opens and again immediately before
activation. The target applies the final state on Paper's main thread, while pre-commit lifecycle
packets are buffered until the gateway commits the target as the controlling session.

Death still produces one public Minestom death screen, but respawn is now sent to the real active
Paper player rather than also running the old semantic respawn implementation. Paper chooses the
same-world respawn and sends the resulting position and complete state back to the public client.

See [`docs/PAPER_OWNED_EFFECTS_XP_ATTRIBUTES_LIFECYCLE.md`](docs/PAPER_OWNED_EFFECTS_XP_ATTRIBUTES_LIFECYCLE.md).

## v0.2.4.1 Paper-owned drop and pickup authority fix

- `Q` and `Ctrl+Q` are forwarded as native player-action packets to the active real Paper player.
- Paper removes the exact held item, fires normal Bukkit/Paper drop events, and creates the real item entity.
- Drop packets are consumed while a Paper inventory session is preparing or switching, preventing Minestom from mutating a second inventory copy.
- Final handoff capture waits briefly for a just-forwarded Paper inventory action/correction, closing the drop-then-cross race between the backend TCP session and the inventory export request.
- Gateway semantic pickup is disabled while any real Paper session owns that player's inventory; the backend Paper player performs native pickup and sends the authoritative inventory correction.
- The legacy gateway semantic drop/pickup path remains only for players without Paper-owned inventory authority.

## v0.2.4 Paper-owned player inventory

Paper is now authoritative for the normal player inventory even when no external GUI is open.
Window-0 clicks, selected-hotbar changes, creative slot actions, plugin mutations, Paper-originated durability changes, armour,
offhand, and cursor updates travel through the active real Paper player. Minestom retains only a
synchronized shadow inventory and its local click handler is cancelled for Paper-owned actions.

Prepared handoff exports the source Paper inventory when the target is opened and again immediately
before activation. The final capture closes the source menu, resolves cursor state on Paper's main
thread, transfers all persistent player slots with serialized Bukkit item metadata, activates the
target, and resends its complete inventory after the gateway commits the new control pointer.

See [`docs/PAPER_OWNED_PLAYER_INVENTORY.md`](docs/PAPER_OWNED_PLAYER_INVENTORY.md).

## 0.2.6.18 — avoid door OPEN → CLOSED → OPEN prediction flicker

A normal door-use packet now defers the client's block-prediction ACK until
Paper returns both authoritative door states. Gateway validates and applies
the two halves on one Minestom tick, sends the block corrections and only
then acknowledges that client sequence. A short sequence fence prevents an
older queued door push from undoing the result. The RPC contains **two
compact block deltas**, not a full chunk. See
[`docs/DOOR_PREDICTION_RECONCILIATION_0_2_6_18.md`](docs/DOOR_PREDICTION_RECONCILIATION_0_2_6_18.md).
Keep PR #6 in draft pending live Minecraft confirmation.

## 0.2.6.16 — no second native chunk secret in automatic mTLS mode

In automatic certificate mode, leave both Gateway's
`transport.nativeChunkTransportSharedSecret` and Paper's
`nativeChunkTransport.sharedSecret` empty. Native binary TCP now
uses the already-configured **per-shard enrollment token** as its independent
HMAC key, after the Gateway verifies that shard's current mTLS identity.
A global explicit 32+ character shared secret remains supported, and
is still required for manually managed TLS certificates.

The two shard token values in Gateway's
`servermesh-security/enrollment-tokens.json` must be copied separately
to their corresponding Paper `meshSecurity.enrollmentToken` fields.
No new token or second password is needed for binary chunks.

## 0.2.6.15 — shaded JAR signature hotfix

The Bouncy Castle certificate libraries included signed JAR metadata that
became invalid when Maven Shade repackaged the dependencies. All deployable
shaded modules now remove the original `META-INF/*.SF`, `*.RSA`,
`*.DSA` and `*.EC` files; the executable JAR has a new manifest,
so those original signatures cannot remain valid. This fixes Java's
`Invalid signature file digest for Manifest main attributes` startup error.

Local `bash scripts/build.sh` and GitHub Actions now read and verify every
entry in each packaged deployable JAR before declaring a build successful.
**Do not disable JVM signature verification.** Deploy matching Gateway,
Paper adapter and Bootstrap artifacts from 0.2.6.15.

## Automatic TLS certificate enrollment for hosted servers (0.2.6.14)

**No root/shell, manually generated PKCS12 files, custom environment variables,
or new network port required.** After editing `gateway.json` with shard
routes and restarting Gateway, it creates its private CA and per-shard
enrollment tokens inside its own `servermesh-security/` directory.
Paste each shard's token into its Paper adapter `meshSecurity.enrollmentToken`
and restart Paper: the adapter generates a private key, authenticates the
Gateway, enrolls for a signed certificate and then uses mutual TLS for normal
control/chunk traffic. The same identity is shared with the pre-start
Bootstrap launcher, where enabled.

Adding/removing configured shards reconciles tokens and authorized identities
automatically on **Gateway restart**. Paper verifies/renews its identity on
**Paper restart**. Existing world folders remain untouched.

Read [`docs/AUTO_MTLS_0_2_6_14.md`](docs/AUTO_MTLS_0_2_6_14.md)
for full instructions, trust model, backups and private hosting considerations.

## Gateway configuration v2 — grouped, compact and backward compatible

The recommended [`configs/gateway.json`](configs/gateway.json) now uses
`formatVersion: 2` and **63 clearly grouped options** instead of 289 flat
settings. The full previous example is preserved in
[`configs/gateway.full-reference.json`](configs/gateway.full-reference.json).
Existing flat Gateway configs still load unchanged, and the startup audit
creates a private `gateway.json.organized.json` proposal for review rather
than overwriting real ports, world identities, credentials or shards.

See [`docs/GATEWAY_CONFIG_V2_0_2_6_13.md`](docs/GATEWAY_CONFIG_V2_0_2_6_13.md)
for section names and safe Pterodactyl migration steps.

## Strict mesh TCP and mTLS (0.2.6.13)

**Breaking transport migration:** Gateway and all Paper adapters must upgrade
together. HTTP-backed node API and HTTP fallback are disabled. All mesh
control, block mutations, health, entity queries, chunks, deltas and
world-profile/bootstrap traffic use authenticated **TLS 1.3 TCP** on the
existing private Gateway transport port (default 25700). The public
Minecraft listener remains vanilla TCP, and the private Gateway-to-Paper
Minecraft player socket requires separate TLS tunneling to gain mTLS.

Ordinary block mutations send compact acknowledgments instead of re-encoding
entire chunks, and targeted cache invalidation follows authoritative Paper
deltas. Configure PKCS12 client/server stores and exact shard identity SANs
before upgrading; this build refuses plaintext peers or old HTTP configs.

Read [`docs/TCP_ONLY_MTLS_0_2_6_13.md`](docs/TCP_ONLY_MTLS_0_2_6_13.md)
for certificate generation, one-time Pterodactyl environment setup, rollout,
rollback and limitations.

## Container Bootstrap (0.2.6.12)

ServerMesh now ships a standalone `servermesh-bootstrap.jar` for Java 21+
Paper hosts. After one-time Pterodactyl/Docker startup configuration, the
launcher fetches a signed shard-scoped world profile from Gateway's existing
private mesh port 25700, safely stages **new** vanilla Overworld worlds before
Paper's first boot, and then supervises the regular Paper JVM. No separate
provisioning utility is needed for later restarts. It refuses to modify old
worlds and cannot silently replace an already-generated seed.

See [`docs/CONTAINER_BOOTSTRAP_0_2_6_12.md`](docs/CONTAINER_BOOTSTRAP_0_2_6_12.md)
for setup, security, CLI arguments and Pterodactyl-specific instructions.

## World profile admission and new-shard provisioning (0.2.6.11)

A Gateway World Profile can reject incompatible Paper shard seeds, Minecraft
versions and observed generator/datapack settings before a shard joins the
logical world. Use `/servermesh world` in-game for concise shard admission
states. Enforcement remains disabled until explicitly configured.

For a **new, never-generated** vanilla Overworld Paper shard, the dedicated
offline `PaperShardProvisioner` command can stage the approved world seed in
`server.properties` before first boot. It defaults to dry-run, refuses
existing worlds and never rewrites `level.dat`. See
[`docs/SHARD_PROVISIONING_0_2_6_11.md`](docs/SHARD_PROVISIONING_0_2_6_11.md)
for prerequisites, the command and safety limitations.

## Build

Requires Java 21 and Maven. The current project version is stored in `VERSION`; startup logs and versioned JAR names use the same value.

```bash
./scripts/build.sh
```

Equivalent:

```bash
mvn -DskipTests clean package
```

After building, find the deployment-ready JARs under `dist/` using stable names:

```text
dist/servermesh-gateway.jar
dist/servermesh-node-paper-adapter.jar
dist/servermesh-bootstrap.jar
```

The standalone demo node is only bundled when you run `bash scripts/build-without-paper.sh`, which produces a gateway + demo-node bundle instead.

For builds generated entirely on GitHub and server deployment instructions, see
[Build and deploy](docs/BUILD_AND_DEPLOY.md). GitHub Actions publishes the same
`dist/` bundle as a downloadable workflow artifact.

## Run the demo

Open three terminals.

Terminal 1:

```bash
./scripts/run-west-node.sh
```

Terminal 2:

```bash
./scripts/run-east-node.sh
```

Terminal 3:

```bash
./scripts/run-gateway.sh
```

Then connect your Minecraft client to:

```text
localhost:25565
```

You should spawn just west of `x = 0`. Walk east. The gateway stays as your only server connection, but authority should change from `west` to `east` when crossing the border.

The action bar shows the current mesh shard.

## Shard death test

With both nodes and the gateway running, close either `run-west-node.sh` or `run-east-node.sh`.

The gateway now checks each shard's `/health` endpoint every second. When a shard goes offline, the gateway:

```text
marks the shard offline
invalidates cached chunks from that shard
unloads already streamed chunks owned by that shard
reloads nearby chunks as empty fallback chunks
blocks movement into the offline region
```

So if you stop the east node, the sand side should disappear or unload/reload as empty terrain near the player. When you start the east node again, the gateway detects it, invalidates the fallback chunks, and streams the sand side back in.

## Important design rule

For V2, shards should send **semantic mesh state** to the gateway, not raw Minecraft packets.

Good:

```json
{
  "type": "CHUNK_SNAPSHOT",
  "shardId": "east",
  "chunkX": 0,
  "chunkZ": 0,
  "layers": [
    { "fromY": 0, "toY": 78, "block": "minecraft:stone" },
    { "fromY": 78, "toY": 80, "block": "minecraft:sandstone" },
    { "fromY": 80, "toY": 81, "block": "minecraft:sand" }
  ]
}
```

Avoid repeating the V1 mistake:

```text
fake Minecraft client connects to shard
shard emits raw packets
router tries to inject raw packets into a different real client session
```

That approach creates duplicated protocol state, duplicated entity id spaces, and brittle packet ordering.

## Next steps

1. Replace HTTP with a persistent control/data stream with request ids and backpressure.
2. Add explicit `ChunkDelta` messages for block changes.
3. Add global entity ids and entity snapshot/delta streaming.
4. Add block interaction routing: block action goes to the shard owning that chunk.
5. Add overlap ownership rules near borders.
6. Add shard-side simulation ticks and gateway-side reconciliation/correction.

## Health recovery notes

This build includes the first recovery fix for shard restarts:

- shards now move through `offline -> recovering -> online` instead of jumping directly back to online;
- movement/authority handoff into a recovering shard is blocked until the settle window completes;
- stale empty fallback chunks are unloaded before real chunks are requested again;
- recovered chunks are reloaded a couple of ticks after unload to avoid Minestom reusing stale chunk objects;
- authority handoff has a small hysteresis/cooldown so standing on the border does not spam `west -> east -> west`.

Config knobs in `configs/gateway.json`:

```json
"shardRecoverySettleMillis": 2000,
"handoffHysteresisBlocks": 4.0,
"handoffCooldownMillis": 750
```



## Recovery refresh fix

This build adds an explicit two-phase client refresh when a shard comes back online:

1. The gateway sends `UnloadChunkPacket` for chunks owned by the recovering shard.
2. The gateway removes stale server-side chunks from the Minestom instance.
3. After the recovery settle delay, it reloads the current player interest window from the recovered shard.
4. It explicitly sends fresh chunk data packets back to nearby players.

This fixes the previous behavior where the recovered shard could become `ONLINE` while the client still saw void because Minestom's view tracker believed the chunks were already known to the player.

### Client chunk refresh note

The gateway no longer sends raw `UnloadChunkPacket` for visible shard-failure refreshes.
When a shard goes offline, its visible chunk columns are rewritten as explicit empty chunks instead.
This avoids client-side neighbor chunk mesh glitches where the still-online side looked partially texture-unloaded.
When the shard returns, those same chunk columns are rewritten with fresh shard snapshots and resent.

## Block interaction routing

This build adds the first gameplay-authority path for block changes.

When a player breaks or places a block, the gateway:

```text
cancels the local Minestom mutation
resolves the block's owning shard from its x/z coordinate
rejects the action if that shard is offline or recovering
POSTs /block/mutate to the owning shard
receives the authoritative chunk snapshot back
rewrites/resends that chunk to the client
```

This means west-side block changes are owned by the west node and east-side block changes are owned by the east node. If east is offline, placing/breaking east-owned blocks is denied while west-owned blocks still work.

Current limitations:

```text
mutations are kept in memory only
only full-chunk snapshot refresh is used after a mutation
block state/properties are simplified to the default block key
no inventory/survival validation yet
no cross-shard entity/block interaction model yet
```

### Notes on block routing

Block break/place is routed through the gateway to the owning shard, but the gateway now applies a
single optimistic block update immediately and avoids full chunk rewrites for normal block actions.
This prevents rapid block placement/breaking from producing stale snapshot rollbacks.

## Block interaction packet-ack fix

This build changes block routing from Minestom's high-level block place/break events to the raw client block packets. The gateway now acknowledges the client's block-change sequence immediately with `AcknowledgeBlockChangePacket` and sends a single `BlockChangePacket` for the target block before persisting the mutation to the owning shard.

This fixes the earlier delayed placement behavior where several placed blocks could remain client-predicted/invisible until a later unrelated right-click flushed them. It also reduces the break-block reappearing flicker caused by missing or delayed prediction acknowledgements.


## Block validation

The gateway now performs first-pass vanilla-style block validation before routing placement/break mutations. It rejects placement outside build height, too far from the clicked block, against air, into occupied non-replaceable blocks, and inside the player collision box. It also rejects breaking air or blocks outside reach. Full vanilla placement state rules are still future work.

## Entity streaming MVP

This build adds the first shard-owned entity stream.

Each node exposes `/entities/near`. The gateway polls online shards around connected players, then materializes the returned semantic entity snapshots as real Minestom entities in the one client-facing gateway instance.

For the demo configs:

```text
west node -> cow named "west shard cow"
east node -> villager named "east shard villager"
```

Important behavior:

```text
entities are owned by shard id + mesh entity id
Minecraft protocol entity ids are created only by the gateway
when east goes offline, east-owned entities despawn
west-owned entities remain
when east recovers, the east entity respawns without reconnecting
entities outside the player interest radius despawn after a short grace window
```

New gateway config knobs:

```json
"entityStreamIntervalMillis": 250,
"entityStreamRadiusBlocks": 96.0,
"entityMissingDespawnMillis": 1250
```

Current limitations:

```text
entities are static demo snapshots
no entity movement interpolation yet
no mob AI yet
no damage/interact routing yet
no cross-shard entity handoff yet
```


## Entity interaction routing

This build routes client entity actions back to the owning shard.

```text
client attacks/right-clicks gateway entity
  -> gateway maps Minecraft entity id to mesh entity id
  -> gateway checks owning shard health and reach distance
  -> gateway POSTs /entity/interact to the shard
  -> shard updates semantic entity state
  -> gateway updates the visible entity name or despawns it
```

Demo behavior:

```text
right-click cow/villager -> routed to west/east and increments a shard-side counter
attack cow/villager      -> routed to west/east and decrements shard-side demo health
third attack             -> shard removes the entity; gateway despawns it
offline shard            -> interactions against its entities are denied/despawned
```

This proves the gateway mapping path:

```text
client entity id -> mesh entity id -> owning shard id -> shard endpoint
```

Current limitations: no real mob AI, no vanilla damage rules, no drops, no inventory checks, and no cross-shard entity handoff yet.

### Entity interaction dedupe

Entity right-clicks are normalized before routing. Modern clients may emit both `INTERACT_AT` and `INTERACT`, and may also try off-hand after main-hand. The gateway now treats these as one semantic mesh interaction per player/entity/action within a short dedupe window, and ignores off-hand duplicate interaction packets for this MVP.



## Moving entity snapshots

This build adds prototype entity movement. Each shard moves its demo entity in a small loop inside its own region. The gateway polls entity snapshots more frequently and teleports the client-visible gateway entity to the shard-owned semantic position. This proves that entity movement can be streamed from multiple shards without transferring the player connection.

## Cross-shard entity handoff

This build adds the first authority-transfer path for semantic entities.

The demo west cow starts near the `x = 0` seam and is allowed to move outside the west shard's hard bounds. When the gateway sees a shard-owned entity far enough inside another shard's region, it coordinates a handoff:

```text
west shard streams cow at x > 0
  -> gateway detects east owns that position
  -> gateway imports the cow into east
  -> gateway exports/removes the cow from west
  -> gateway keeps the same client-visible entity alive
  -> future interactions route to east
```

New gateway config knobs:

```json
"entityHandoffEnabled": true,
"entityHandoffHysteresisBlocks": 2.0,
"entityHandoffCooldownMillis": 1500
```

New node demo-motion config knob:

```json
"demoEntityMotionCanCrossShardBounds": true
```

Expected test behavior:

```text
1. Start west node, east node, and gateway.
2. Join the gateway.
3. Watch the named west cow near the border.
4. When it moves a couple blocks into the east region, the gateway logs an entity handoff.
5. The cow should stay visible instead of despawning/reappearing.
6. Attacks/right-clicks after handoff should route to east.
7. If it later moves back into west, ownership can transfer back.
```

Current limitations:

```text
handoff is gateway-coordinated over HTTP, not an ordered persistent stream yet
import happens before export to avoid a visible gap, so a very short duplicate-authority window can exist internally
motion is still demo math, not real AI/pathfinding
entity state is still in memory only
```

### Entity handoff continuity

This build fixes the moving-entity handoff offset. When a demo entity transfers between shards, the target node preserves the entity's world-space motion instead of treating the transfer position as a new orbit centre.

### Player authority + shadow replication

This version adds the first player authority layer. The gateway now sends semantic player state to shard nodes while keeping the real Minecraft client connected only to the gateway.

Current behavior:

```text
movement input -> current authority shard
near border    -> neighboring shard receives shadow snapshots
cross seam     -> target shard prepares import, then promotes authority
old shard      -> demotes authority and keeps a shadow while nearby
```

Useful checks:

```text
/gateway actionbar: Mesh shard: west/east | shadows: ...
GET /health on a shard: authorityPlayers, shadowPlayers, preparedPlayers
```

New gateway config:

```json
"playerShadowRadiusBlocks": 20.0,
"playerShadowUpdateIntervalMillis": 100
```

## ServerMesh V2 - player visibility milestone

This build adds the first mesh-controlled player visibility layer.

New shard endpoints:

```text
GET  /debug/players
POST /players/near
```

`/debug/players` shows the full player state stored on a shard:

```json
{
  "shardId": "east",
  "authorityPlayers": [],
  "shadowPlayers": [
    {
      "username": "PlayerA",
      "state": "shadow",
      "authorityShardId": "west",
      "storedOnShardId": "east"
    }
  ],
  "preparedPlayers": []
}
```

`/players/near` is used by the gateway to build visibility sets from shard-owned semantic state instead of blindly showing every real player in the Minestom gateway instance.

Expected behavior with two clients:

```text
near each other on the same shard        -> players can see each other
near each other across the seam          -> players can see each other through authority/shadow state
farther than playerVisibilityRadiusBlocks -> players are hidden from each other
shard offline                            -> snapshots from that shard stop contributing to visibility
```

New gateway config:

```json
"playerVisibilityEnabled": true,
"playerVisibilityIntervalMillis": 150,
"playerVisibilityRadiusBlocks": 96.0,
"playerVisibilityIncludeShadows": true,
"playerVisibilityMissingGraceMillis": 750
```


### Player visibility offline-owner fix

Player visibility now stores both the shard that reported a player snapshot and the player's authoritative shard. This prevents stale shadow copies on a still-online neighbor from keeping a player visible after the player's owning shard goes offline.

## Offline guardrails

This build adds a central offline guardrail listener attached to the shard health monitor.
When a shard enters `offline` or `recovering`, the gateway now applies the same availability decision across systems:

```text
chunk stream      -> shard-owned chunks are replaced with empty columns
player authority -> players owned by that shard are frozen
movement          -> movement into unavailable regions is cancelled
block actions     -> block break/place is denied and client prediction is acknowledged/rolled back
entity actions    -> mesh entity interactions against unavailable shards are denied
entity stream     -> visible entities owned by the unavailable shard despawn immediately
player visibility -> stale authority/shadow player records involving the unavailable shard are purged
handoff           -> player/entity handoff into unavailable shards remains blocked
```

If a player's authority shard dies while they are standing inside it, the gateway keeps the client connected but freezes gameplay authority instead of attempting an unsafe emergency transfer. When the shard finishes `offline -> recovering -> online`, the gateway re-promotes that player's authority on the recovered shard and unfreezes them.

New config knobs:

```json
"freezePlayersWhenAuthorityShardUnavailable": true,
"repromotePlayersAfterAuthorityShardRecovery": true,
"clearStaleStateWhenShardUnavailable": true
```


## Player state authority and player combat routing

This build adds the first player gameplay-state authority path. The gateway still owns the real client session, but the shard that owns a player now stores semantic player state:

```text
health
food
alive/dead
last pose/input sequence
authoritative/shadow/prepared state
```

New node endpoint:

```text
POST /player/damage
```

When one player attacks another, the gateway resolves the target player's authority shard and sends the damage request there. The target shard mutates health/alive state and returns the authoritative snapshot. The gateway then mirrors that state back onto the real connected player. This proves that player gameplay state can be owned by a shard even though the player is only connected to the gateway.

Useful debug endpoint:

```text
GET /debug/players
```

The response now includes `health`, `food`, and `alive` for authority, shadow, and prepared player records.

Current limitations:

```text
combat is simple fixed demo damage
no armor/tool/crit/cooldown math yet
no respawn flow yet
inventory is still gateway/client-side only
player health is mirrored over HTTP polling/response, not a persistent delta stream yet
```

## Player death and respawn

This build adds the first shard-authoritative death/respawn loop.

New node endpoint:

```text
POST /player/respawn
```

Flow:

```text
player takes lethal mesh damage
        -> target authority shard marks health=0 alive=false
        -> gateway mirrors dead state to the real client
        -> player receives the normal death/respawn flow
        -> PlayerRespawnEvent is routed back to the authority shard
        -> shard restores health/food/alive at the configured respawn pose
        -> gateway applies the returned snapshot and teleports the real player
```

New gateway config knobs:

```json
"playerRespawnHealth": 20.0,
"playerRespawnFood": 20,
"freezeDeadPlayersUntilRespawn": true
```

Dead players are blocked from movement, block actions, entity interactions, and player attacks until the respawn request completes. This keeps gameplay state owned by the shard instead of allowing the gateway/client to continue mutating the world while dead.

## Combat feedback and knockback

This build adds the first shard-authoritative combat feedback layer on top of player damage/death.

Player attacks now flow like this:

```text
client attack packet
        -> gateway resolves target player
        -> gateway resolves target player's authority shard
        -> POST /player/damage with damage, cooldown/invulnerability and knockback parameters
        -> authority shard applies damage and calculates knockback direction
        -> gateway applies health, hurt animation, hurt sound, and velocity to the real target client
```

New gateway config options:

```json
"playerAttackCooldownMillis": 450,
"playerDamageInvulnerabilityMillis": 500,
"playerKnockbackHorizontal": 0.65,
"playerKnockbackVertical": 0.36
```

The shard now owns the target-side invulnerability window. If a hit arrives while the target is still invulnerable, the shard returns the current authoritative snapshot with `damaged=false`, and the gateway does not apply new hurt animation or knockback.

Current limitations: knockback is intentionally simple and does not yet account for sprinting, enchantments, shields, armor, attack strength, critical hits, status effects, or vanilla-specific combat math. The useful mesh milestone is that motion feedback is now decided by the authority shard and applied back through the single gateway session.

## Node API abstraction

This build adds `servermesh-node-api` so the gateway no longer depends directly on the current
standalone demo node implementation. Gateway systems now talk to `MeshNodeClient`, and the current
HTTP/JSON implementation is only one adapter:

```text
servermesh-gateway feature code
        |
        v
servermesh-node-api / MeshNodeClient
        |
        v
HttpMeshNodeClient
        |
        v
servermesh-node demo HTTP endpoints
```

`configs/gateway.json` now includes:

```json
"nodeTransport": "http-json"
```

That is the only implemented transport right now, but the point is to prepare for a future
`servermesh-node-paper-adapter` where Paper runs the shard simulation and exposes the same mesh
contract to the gateway.

## Paper adapter spike

This build includes `servermesh-node-paper-adapter`, a first Paper plugin implementation of the same node HTTP/JSON contract used by the demo node.

Use it to test a mixed backend setup:

```text
west = servermesh-node demo
east = Paper server running ServerMeshPaperAdapter
gateway = unchanged ServerMesh gateway
```

The Paper adapter can stream Paper world chunks, mutate Paper blocks through the mesh API, stream Paper entities, and expose the same player authority/debug endpoints. See `docs/PAPER_ADAPTER_SPIKE.md` and `servermesh-node-paper-adapter/README.md`.

Important: this is not full Bukkit plugin compatibility yet. Normal `BlockPlaceEvent`/`BlockBreakEvent` need a real Bukkit `Player`, while the player is currently connected to the gateway. The adapter fires `ServerMeshBlockMutationEvent` as the first plugin-visible hook.

## Paper health/offline behavior

For Paper-backed shards, the gateway now uses a small health debounce. A single slow `/health` response does not mark the shard offline; the default is three consecutive failed probes. This avoids false `OFFLINE -> RECOVERING -> ONLINE` cycles while Paper is generating/loading terrain or processing mesh block actions.

See `docs/PAPER_HEALTH_HOTFIX.md` for the config knobs.


## Persistent transport v1

This build includes a first persistent shard-to-gateway transport on port `25700`. It currently carries shard `HELLO` and continuous `STATUS` snapshots and is used by gateway health checks before falling back to HTTP. HTTP remains enabled for chunks, mutations, and debug endpoints. See `docs/PERSISTENT_TRANSPORT.md`.

## Persistent request/reply migration

This build keeps the existing HTTP node API, but the gateway now prefers the
persistent shard socket for small request/reply operations when
`persistentTransportRequestReplyEnabled` is true.

Moved to persistent-first:

- player authority prepare/promote/demote/shadow/input
- player damage/respawn
- entity interact/import/export
- legacy authority promote/demote

HTTP remains the source for chunk snapshots, block mutations, prewarm, and debug.
If a persistent request fails, the gateway falls back to HTTP by default so the
prototype remains easy to test while the transport is being migrated.


## Paper live block bridge

This build includes the first Paper -> gateway live world update path. Paper block changes now mark the Paper snapshot cache dirty and push `/block/delta` over the persistent transport, so gateway-connected players can see Paper-side/plugin-side block changes without waiting for a full chunk reload. See `docs/PAPER_LIVE_BLOCK_BRIDGE.md`.

## Latest Paper simulation bridge patch

The Paper adapter now keeps gateway-observed chunks loaded with plugin chunk tickets so Paper physics/entities can tick even when players are only connected through the ServerMesh gateway. It also rejects unknown block materials instead of falling back to stone.

## Latest: Paper entity delta bridge

Paper-backed shards can now push live entity updates to the gateway over the persistent transport. This makes Paper-side simulation such as falling sand/gravel, moving mobs, and removed entities update faster than the older `/entities/near` polling path.

See `docs/PAPER_ENTITY_DELTA_BRIDGE.md`.

## One-world validation focus

The current focus is ordinary Overworld gameplay across Paper shards before additional portal-only
features. The gateway includes a safe reconnect hold for offline/recovering persisted-location
shards and a guided test suite:

```text
/servermesh status
/servermesh test start core
```

See `docs/ONE_WORLD_SAFE_JOIN_AND_CORE_TEST_FOUNDATION.md`.

## Guided one-world validation reports

The gateway's `/servermesh test start core` suite saves checkpointed text and JSON reports under `test-reports/`. Use `/servermesh test report` for a brief summary and paths, `/servermesh test report chat [page]` for paginated in-game output, and `/servermesh test reports` to list recent saved runs. See `docs/ONE_WORLD_CORE_TEST_REPORT_PERSISTENCE.md`.

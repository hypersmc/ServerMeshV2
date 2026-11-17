# ServerMesh V2 Architecture

## Goal

A Star-Citizen-inspired mesh where the Minecraft client remains on one session while chunks/entities/state are streamed from multiple shard nodes.

## Non-goals

- Not a normal Velocity/Bungee server transfer system.
- Not raw packet splicing from backend worlds into the public client session.
- Not a SubServers-like orchestration layer.

## Real Paper player compatibility plane (v0.2.0)

The semantic mesh remains the source of chunks, entities, authority decisions, and
failure handling. In addition, the gateway can open one private Minecraft protocol
session to the currently authoritative Paper shard. This session exists so Paper can
create its normal `ServerPlayer`/`CraftPlayer` and expose standard Bukkit player
lifecycle and command behavior.

```text
public client <-> Minestom gateway
                    |
                    | semantic mesh state to all relevant shards
                    |
                    +-- private ticketed player session --> current Paper authority
```

The private session is not a second public player transfer and is not used to splice
Paper's chunk or entity packet stream into the real client. v0.2.0 forwards only login
lifecycle, movement, commands, teleport/player-loaded acknowledgements, and system-chat
output. The existing semantic routes remain active for gameplay mutations.

A short-lived ticket is issued only when the Paper adapter's semantic player authority
service confirms that the shard owns that UUID. During `AsyncPlayerPreLoginEvent`, the
adapter replaces the synthetic offline-mode profile with the real UUID/name/skin.
After `PlayerJoinEvent`, the gateway verifies the result through
`Bukkit.getPlayer(uuid)` before routing commands as the real player.

Authority changes currently close the old backend connection and create a new one. A
later milestone will turn that lifecycle into a transactional, seamless backend-player
handoff.

## Authority model

The gateway owns the client session and decides which shard currently owns a player based on static regions.

For the demo:

```text
west shard: x < 0
east shard: x >= 0
```

When the player crosses `x = 0`:

```text
1. Gateway promotes authority on the new shard.
2. Gateway demotes authority on the old shard.
3. Gateway routes player input frames to the new authoritative shard.
4. The client connection does not change.
```

## Chunk streaming model

The gateway uses a Minestom `Generator`. When Minestom asks for a chunk, the gateway:

```text
1. Resolves the chunk owner using RegionDirectory.
2. Requests /chunkSnapshot from the owning shard.
3. Converts semantic BlockLayer data into Minestom blocks.
4. Sends the chunk to the client through the normal Minestom connection.
```

This keeps one clean Minecraft protocol stream instead of trying to merge streams from multiple backend Minecraft servers.

## Interest window

`InterestWindowStreamer` watches player movement and loads chunks around the player. It also tells all shards to prewarm nearby chunks.

This is currently simple and intentionally aggressive. Later it should become:

- distance-based
- velocity-aware
- border-aware
- throttled
- cancellable when the player moves away

## Shard health / visibility invalidation

The gateway probes each shard's `/health` endpoint. If a shard transitions offline, the gateway invalidates all cached chunk snapshots for that shard and unloads currently loaded chunks whose owner is that shard. Nearby chunks are then re-requested; because the owner is offline, the generator intentionally emits an empty fallback chunk instead of stale terrain.

When the shard comes back online, the same refresh path unloads the empty fallback chunks and reloads live shard-backed terrain.

This is still a prototype recovery model. A production mesh would need persistent streams, resync generations, rollback/freeze rules for players inside failed regions, and replicated ownership state.

## Why HTTP/JSON first?

HTTP/JSON is not the final protocol. It is used here to keep the first version readable and easy to debug.

Later protocol requirements:

- persistent connection
- request ids
- per-player stream ids
- ordered chunk/entity deltas
- backpressure
- reconnect/resync
- health checks
- version negotiation

## Shard restart recovery model

Shard health is intentionally not a raw boolean. A returning shard must pass through a `RECOVERING` state before it can receive authority again. This avoids the failure mode where the gateway reloads chunks and flips player authority while the shard process has only just started answering `/health`.

Current transition flow:

```text
ONLINE -> OFFLINE
  invalidate shard chunk cache
  unload loaded chunks owned by that shard
  block movement/authority into that region

OFFLINE -> RECOVERING
  shard answered /health again
  invalidate cache again
  unload stale fallback chunks
  keep movement/authority blocked

RECOVERING -> ONLINE
  wait shardRecoverySettleMillis
  verify /health once more
  invalidate cache again
  unload stale chunks
  reload nearby player windows from real shard data
  allow authority handoff again
```

Authority handoff also uses border hysteresis plus a short cooldown. This is required because Minecraft client prediction can produce tiny position oscillations around a shard border, especially directly after a chunk unload/reload.

### Client chunk refresh note

The gateway no longer sends raw `UnloadChunkPacket` for visible shard-failure refreshes.
When a shard goes offline, its visible chunk columns are rewritten as explicit empty chunks instead.
This avoids client-side neighbor chunk mesh glitches where the still-online side looked partially texture-unloaded.
When the shard returns, those same chunk columns are rewritten with fresh shard snapshots and resent.

## Block interaction routing

The gateway now owns block mutation routing instead of letting the local Minestom instance mutate terrain directly.

```text
PlayerBlockBreakEvent / PlayerBlockPlaceEvent
        |
        v
BlockInteractionRouter
        |
        v
RegionDirectory.ownerForBlock(x,z)
        |
        +--> west /block/mutate
        +--> east /block/mutate
```

The shard stores single-block overrides in its semantic chunk state and returns a fresh `ChunkSnapshot` after every accepted mutation. The gateway applies that snapshot into the client-facing Minestom chunk and force-sends the chunk to nearby players.

This is intentionally still semantic-state based: shards do not emit Minecraft packets, and the gateway remains the single owner of the real Minecraft packet stream.

## Block mutation routing race fix

The first block-routing build resent a full authoritative chunk snapshot after every break/place.
That proved too noisy for rapid interaction testing: HTTP responses could arrive out of order, so an
older chunk snapshot could overwrite a newer block change. The visible symptom was blocks briefly
disappearing, then reappearing after another action.

The gateway now handles block mutations as ordered optimistic single-block updates:

1. Cancel Minestom's default local mutation.
2. Resolve the shard that owns the target block.
3. Apply one immediate `setBlock` in the gateway instance so the client sees the result without waiting for HTTP.
4. Send the mutation to the owning shard.
5. Let the shard response update the chunk cache only if it is the latest mutation sequence for that shard chunk.
6. Do not force a full chunk resend for normal break/place operations.

Full chunk rewrites are now reserved for shard visibility events such as offline/recovering/online refresh.

## Block interaction prediction acknowledgements

Minecraft clients optimistically predict block place/break changes and tag them with a sequence number. A mesh gateway that cancels normal server-local block handling must still acknowledge those sequences. Otherwise the client can keep predictions pending and visually apply them later when another interaction is acknowledged.

The gateway therefore handles `ClientPlayerBlockPlacementPacket` and `ClientPlayerDiggingPacket` directly:

1. cancel Minestom's default mutation path,
2. acknowledge the client sequence immediately,
3. send a single authoritative block change packet,
4. forward the mutation to the owning shard asynchronously,
5. roll back the block if the shard rejects or times out.

The node remains authoritative for persistence; the immediate packet is only the gateway's latency-hiding view update.


## Block validation layer

The gateway intercepts raw 1.21 block prediction packets, acknowledges the client sequence, validates the interaction, and only then routes the mutation to the owning shard. Current validation covers build height, reach distance, clicked-air rejection, occupied target rejection, replaceable blocks, solid block vs player collision, and breaking air. Full vanilla state derivation such as stairs, slabs, doors, and orientation-sensitive placement remains future work.

## Entity streaming model

Entities now follow the same rule as chunks: shards provide semantic state, while the gateway owns the actual Minecraft client stream.

The node endpoint is:

```text
POST /entities/near
```

The response contains stable mesh entity ids, shard ids, entity type keys, positions, rotations, and optional display names. The gateway maps those mesh entity ids to Minestom `Entity` instances. This means the Minecraft entity id seen by the client is local to the gateway session, not assigned by the shard.

Failure behavior:

```text
shard offline/recovering -> gateway removes that shard's entities
shard online again       -> gateway polls /entities/near and respawns visible entities
```

This is intentionally snapshot-based for the MVP. The next version should replace polling with ordered deltas over a persistent mesh channel.


## Entity interaction routing

The gateway now intercepts `ClientInteractEntityPacket` for mesh-spawned entities. Since shards do not allocate Minecraft protocol entity ids, the gateway keeps the authoritative translation table:

```text
Minecraft client target id
        |
        v
gateway Minestom Entity
        |
        v
stable mesh entity id
        |
        v
owning shard route
```

The routed request is semantic (`ATTACK`, `INTERACT`, or `INTERACT_AT`) and is sent to `/entity/interact` on the owning node. The demo node keeps simple in-memory entity state: right-click updates a use counter in the name, attacks decrement demo health, and the third attack removes the entity. The gateway applies the returned snapshot or despawns the local entity when the shard reports removal.

This is still not a full combat system. The important architecture point is that the gateway owns the Minecraft protocol object while the shard owns the simulation decision.

### Entity interaction dedupe

Entity right-clicks are normalized before routing. Modern clients may emit both `INTERACT_AT` and `INTERACT`, and may also try off-hand after main-hand. The gateway now treats these as one semantic mesh interaction per player/entity/action within a short dedupe window, and ignores off-hand duplicate interaction packets for this MVP.



## Moving entity snapshots

The current entity stream is semantic rather than packet-spliced. Shards own `MeshEntitySnapshot` state and now update demo entity positions over time. The gateway polls online shards, maps each mesh entity ID to a gateway-owned Minecraft entity ID, and applies the latest position/name/type snapshot in the client-facing instance. When a shard goes offline, its tracked entities are removed; when it returns, fresh snapshots respawn them.

## Entity authority handoff MVP

Semantic entities now have a gateway-coordinated authority handoff path. The gateway treats `MeshEntitySnapshot.entityId` as the stable global mesh id and owns the client-visible Minestom entity id. Shards own simulation authority until the gateway transfers that semantic entity to a different shard.

Flow:

```text
1. gateway polls /entities/near from each online shard
2. gateway sees entity E reported by source shard S
3. gateway resolves the owner for E's x/z position using RegionDirectory
4. if target shard T differs from S and E is past the handoff hysteresis band:
   a. POST /entity/import to T with E's current snapshot
   b. POST /entity/export to S after import succeeds
   c. update the gateway's tracked owner mapping without replacing the client entity
5. future entity interactions route to T
```

Important design choices:

- Import happens before export to minimize visible gaps.
- The gateway keeps the same Minestom `Entity` alive when only `shardId` changes.
- Handoff has a per-entity cooldown to reduce seam ping-pong.
- Node demo entities can optionally move beyond hard shard bounds so the handoff path can be tested.

This is still an MVP. A production mesh protocol should make this a durable transaction with sequence numbers, import/export acks, retry/rollback, and a persistent stream instead of HTTP polling.

## Entity handoff offset fix

The entity handoff path now preserves demo motion continuity when a moving entity crosses shard authority.
The first handoff prototype imported the entity's current world position as the new motion centre on the target shard.
Because demo motion is calculated as `base + orbitOffset`, the next target-shard tick added the orbit radius a second time and made the entity appear offset after crossing.

Transferred entities now derive the hidden motion centre from the incoming position and the current motion phase, so the first post-import snapshot stays at the same world-space position and then continues moving normally under the new shard owner.

## Entity handoff continuity fix

Transferred demo entities keep two positions internally on the node:

- the hidden motion center used by the demo movement loop
- the current visible world-space position streamed to the gateway

During cross-shard import the target node now derives the hidden motion center from the incoming snapshot, but keeps the visible x/y/z exactly equal to the incoming snapshot until the next motion tick. This prevents the one-frame jump toward the hidden center that made entities appear to move inward and then snap back after crossing the seam.

## Player authority and shadow replication MVP

This build adds the first real player-authority layer on top of the single gateway connection.

The client still connects only to the gateway. The gateway now creates semantic `PlayerSnapshot` messages and sends them to shard nodes:

- the current authority shard receives `/input/player` frames
- nearby non-authority shards receive `/player/shadow` snapshots
- border crossing uses `/player/prepareImport` followed by `/player/promote`
- the old authority receives `/player/demote` and keeps a shadow copy while nearby

This gives each shard a clear view of whether a player is authoritative, shadowed, or pending import, without ever transferring the Minecraft client session.

Debugging indicators:

- the action bar now shows `Mesh shard: <owner> | shadows: <ids>`
- shard `/health` includes `authorityPlayers`, `shadowPlayers`, and `preparedPlayers`

This is still an HTTP prototype. A later mesh protocol should replace these calls with an ordered persistent connection.

## Player visibility layer

The gateway now treats real connected players as mesh-visible objects. Minestom's default same-instance player visibility is filtered by `PlayerVisibilityManager`.

Flow:

```text
client movement -> gateway -> authority shard
                              neighbor shards receive shadow snapshots

gateway visibility poll -> shard /players/near
                        -> semantic player snapshots
                        -> viewer-target visibility sets
                        -> Minestom player viewable rules
```

This means a player being visible is no longer just a side effect of two users being on the same gateway JVM. The gateway asks the shard layer which player snapshots are near each viewer, deduplicates authority/shadow copies, and then allows or denies the real Minecraft player entity stream per viewer.

Debug helpers:

```text
GET  /debug/players  on each shard
POST /players/near   on each shard
```


### Player visibility offline-owner fix

Player visibility now stores both the shard that reported a player snapshot and the player's authoritative shard. This prevents stale shadow copies on a still-online neighbor from keeping a player visible after the player's owning shard goes offline.

## Offline guardrails

Shard availability is now handled as a gateway-wide policy rather than a per-feature afterthought.
`ShardHealthMonitor` emits availability transitions, and `OfflineGuardrails` fans those transitions out to the systems that hold shard-derived state.

Current policy:

- `ONLINE` shards may stream chunks, receive input, receive block/entity actions, and accept handoff.
- `RECOVERING` shards are treated as unavailable until the settle delay completes.
- `OFFLINE` shards are unavailable immediately.
- Players whose authority shard becomes unavailable are frozen in-place and stay connected.
- On recovery, the gateway re-promotes frozen players back into their authority shard before gameplay resumes.

This is deliberately conservative. Later builds can add an emergency failover mode where a neighboring shard promotes a recent shadow player if the original authority shard is gone long enough.


## Player state authority

Player movement and visibility now have a matching gameplay-state layer. The gateway remains the only network endpoint for the Minecraft client, but the owning shard stores the player's semantic state.

```text
Client attack packet
        |
        v
PlayerCombatRouter
        |
        v
target player UUID -> target authority shard
        |
        v
POST /player/damage on owning shard
        |
        v
MeshPlayerSnapshot with health/food/alive
        |
        v
Gateway applies state to the real Player session
```

This is intentionally state-first rather than packet-first. The shard does not send raw Minecraft damage packets. It changes semantic player state; the gateway converts that state into the real client session.

`/debug/players` and `/players/near` now include:

```text
health
food
alive
```

That means a handoff can carry health/food/alive state along with the pose, and nearby player snapshots can be used for later combat/AI/visibility decisions.

The first combat rule is deliberately tiny: a player attack applies fixed demo damage to the target player's authority shard. Later this should become a real combat service with cooldowns, tools, armor, effects, knockback, deaths, respawn, and inventory validation.

## Player death and respawn authority

Death is now represented as shard-owned player state rather than a gateway-only event.
A lethal `/player/damage` call mutates the authoritative `PlayerRecord` to `health=0` and `alive=false`.
The gateway mirrors that semantic state into the real Minestom player session.

Respawn follows the same direction of authority:

```text
client respawn request
        -> gateway PlayerRespawnEvent
        -> authority shard /player/respawn
        -> MeshPlayerSnapshot alive=true health/food restored
        -> gateway applies snapshot to real player session
```

While a player is known dead, the gateway denies movement and world/player interactions. This prevents stale client prediction from changing block/entity/player state while the authority shard says the player is dead.

## Combat feedback and knockback

Player-to-player attack routing now has a feedback phase. The gateway still intercepts the Minecraft attack packet, but the target player's authority shard decides whether damage is accepted. The damage request includes the attacker's world position, demo damage, desired knockback strength, and target-side invulnerability duration.

The authority shard:

```text
checks target authority/alive state
checks target-side invulnerability window
mutates health/alive state when accepted
calculates knockback vector from attacker position -> target position
returns authoritative player snapshot + knockback vector
```

The gateway then mirrors that decision back to the real client session:

```text
apply authoritative health/food/alive
trigger hurt animation
play hurt sound
apply velocity knockback
```

This keeps the Minecraft connection gateway-owned while moving combat decisions toward shard-owned simulation authority. It is still a prototype combat model: no armor, shields, weapon cooldown math, sprint knockback, enchantments, critical hits, or knockback resistance yet.

## Node API abstraction

The gateway now depends on `servermesh-node-api` instead of directly depending on the demo node
class structure. The key type is `MeshNodeClient`, a transport-neutral interface for all node
operations used by the gateway:

```text
chunk snapshots
block mutations
entity streams/interactions/import/export
player authority/shadow/input
player visibility streams
player damage/respawn
health checks
cache invalidation
```

The current adapter is `HttpMeshNodeClient`, which maps that interface to the existing HTTP/JSON
endpoints documented in `MeshNodeEndpoints`. This keeps the demo runnable while making the shard
runtime replaceable.

The long-term plugin-compatible direction is:

```text
Minecraft client
      |
      v
ServerMesh Gateway
      |
      +--> Paper shard + ServerMesh Paper Adapter
      +--> Paper shard + ServerMesh Paper Adapter
```

The Paper adapter should implement the same mesh node contract by translating gateway requests into
Bukkit/Paper world, entity, block, and player-state operations. Existing Paper plugins that use
normal Bukkit/Paper APIs are the first realistic target. Packet/NMS-heavy plugins will need extra
compatibility work because the real client connection still terminates at the gateway.

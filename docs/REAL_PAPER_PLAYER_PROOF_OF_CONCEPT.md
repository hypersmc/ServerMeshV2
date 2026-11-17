# Real Paper Player Proof of Concept

Version: `0.2.0`

ServerMesh v0.2.0 adds the first genuine Paper player behind the gateway connection.
The public Minecraft client still connects only to the Minestom gateway. For the
player's current authoritative Paper shard, the gateway opens one private Minecraft
protocol connection. Paper therefore creates its normal internal `ServerPlayer` and
Bukkit/CraftBukkit `Player` object.

```text
Public Minecraft client
        |
        | one public authenticated connection
        v
ServerMesh Gateway (Minestom)
        |
        | private ticketed Minecraft connection
        v
Authoritative Paper shard
        |
        +-- real ServerPlayer / CraftPlayer
        +-- Bukkit.getPlayer(real UUID)
        +-- PlayerJoinEvent / PlayerQuitEvent
        +-- commands dispatched as sender instanceof Player
```

This connection is a compatibility plane, not a return to raw packet splicing. Chunk,
entity, block, authority, and outage handling remain semantic ServerMesh flows owned by
the gateway. v0.2.0 forwards only the minimum protocol needed to prove a real Paper
player: login lifecycle, movement, commands, teleport acknowledgement, player-loaded
acknowledgement, keepalive/configuration handling through MCProtocolLib, and Paper
system-chat output back to the public client.

## Security and Paper server requirements

The Paper Minecraft port is a private backend port. Do not expose it to ordinary
players.

The public gateway remains responsible for authenticating the real Minecraft client.
The private Paper server must use offline mode so the gateway can create the synthetic,
short-lived login used for the backend session:

```properties
online-mode=false
enforce-secure-profile=false
```

Because every private backend player connection normally originates from the gateway
address, disable Bukkit's per-address connection throttle on each participating Paper
shard:

```yaml
# bukkit.yml
settings:
  connection-throttle: -1
```

Keep the Paper port private before disabling this throttle. Otherwise an exposed
offline-mode backend would permit unauthenticated direct connections.

The v0.2.0 direct backend connection does not speak Velocity modern forwarding. Disable
Velocity forwarding on these private Paper listeners:

```yaml
# config/paper-global.yml
proxies:
  velocity:
    enabled: false
```

Bind or firewall the Paper Minecraft port so only the gateway can reach it. When the
gateway and Paper run on the same machine, binding Paper to `127.0.0.1` is recommended.
For separate hosts, use a private address and firewall rules that permit only the
gateway host.

The gateway can limit attempts to route IDs that actually run Paper:

```json
"backendPlayerSessionShardIds": ["overworld-main-east", "nether-main-east"]
```

This prevents standalone semantic/demo nodes such as `west` from receiving backend
Minecraft login requests.

The adapter configuration controls what address the gateway receives:

```yaml
backendPlayerSessions:
  enabled: true
  advertisedHost: 127.0.0.1
  advertisedPort: 0
  ticketTtlMillis: 10000
  hideJoinQuitMessages: true
  syntheticUsernamePrefix: SM
```

`advertisedPort: 0` means the adapter returns `Bukkit.getPort()`. The configured
`shardId` must exactly match the route ID used by `configs/gateway.json`.

The control endpoint and persistent ServerMesh transport are also trusted private
interfaces. The short-lived login username is unguessable and consumed once, but it is
not a replacement for network isolation.

## Login flow

1. The gateway confirms the player's current authority shard is online.
2. It sends `/player/backend/open` with the real UUID, username, current player
   snapshot, authority identity, and skin property.
3. The Paper adapter verifies that this shard currently owns player authority.
4. Paper returns a one-use synthetic username with a short expiry.
5. The gateway opens an offline-mode Minecraft connection using MCProtocolLib.
7. During `AsyncPlayerPreLoginEvent`, the adapter consumes the ticket and replaces the
   synthetic profile with the real UUID, username, and texture property.
8. Paper creates its normal player and fires its normal login/join lifecycle.
9. At `PlayerJoinEvent`, the adapter applies the ServerMesh pose, world, game mode,
   health, food, saturation, absorption, experience, and flight snapshot.
10. The gateway acknowledges Paper's initial teleport and player-loaded state.
11. `/player/backend/status` verifies that `Bukkit.getPlayer(uuid)` returns the active
    player and reports the actual Bukkit implementation class.
12. Only after that verification do normal non-gateway commands switch from the v0.1.7
    console compatibility bridge to the real backend player connection.

Open, status, and close requests are available through both persistent request/reply and
HTTP fallback. Session IDs make ticket creation idempotent. Repeating an open request
for the same session returns the same ticket rather than creating another player.

## Proof command

The Paper adapter registers:

```text
/servermeshbackend
```

Run it from the public client after the gateway reports that the real Paper player is
ready. The expected response includes:

```text
sender instanceof Player = true
registeredBackendSession=true
Bukkit.getPlayer(uuid)==sender=true
uuid=<real gateway UUID>
name=<real gateway username>
bukkitClass=org.bukkit.craftbukkit...CraftPlayer
world=<authoritative Paper world>
position=<gateway position mirrored to Paper>
```

The response travels through Paper's normal player command output, into the private
backend connection, and back to the original Minestom player. Adventure components are
kept intact by the normal Paper protocol path.

## Expected diagnostics

Paper:

```text
Issued real backend player ticket player=HypersMC ...
Real backend Paper player joined player=HypersMC ... bukkitClass=...CraftPlayer Bukkit.getPlayer=true
```

Gateway:

```text
[gateway] opening real backend Paper player ...
[gateway] real backend Paper protocol ready ...
[gateway] real backend Paper player verified ... class=...CraftPlayer
[gateway] real-backend command ... sender=BukkitPlayer
```

Disconnecting the public client should produce one backend quit. Reconnecting should
produce one new session with no ghost player left in `/list`.

## Scope and limitations

v0.2.0 is deliberately a proof of concept, not the completed compatibility layer.

Implemented:

- One real Paper player on the current authoritative Paper shard.
- Real UUID, username, and skin profile replacement.
- Normal Paper login, join, quit, and Bukkit player registration.
- Current gateway pose and core state applied on join.
- Gateway movement mirrored to the backend player.
- Commands executed through Paper as the actual player.
- Paper system-chat command output, including overlay action bars, returned to the public client.
- Clean frontend disconnect and shard-unavailable teardown.
- Recreate-on-authority-change behavior.
- Existing v0.1.7 console command bridge retained as startup/failure fallback.

Not implemented yet:

- Seamless backend-player handoff. A shard authority change currently causes a normal
  Paper quit on the old shard and join on the new shard.
- Full bidirectional player-state authority. The gateway still owns the public state
  model; Paper-side inventory, health, hunger, effects, and XP changes are not yet
  continuously mirrored back.
- General packet forwarding. Inventory GUIs, titles, boss bars, sounds, plugin channels,
  resource packs, and arbitrary plugin packets are not yet bridged.
- Paper-originated teleports. The gateway currently reasserts its own position after a
  backend teleport correction.
- Native forwarding of block, entity, inventory, food, or combat actions. Those still
  use the existing semantic ServerMesh routes.
- Shared player-data persistence between separate Paper shard directories.
- Broad compatibility claims for ProtocolLib, anti-cheat, login, or direct-network
  plugins.

Because Paper creates a genuine player with the real UUID, it may load and save normal
Paper player data. Keep test shards backed up and do not treat independent shard
`playerdata` directories as a final persistence design.

## Runtime test checklist

1. Fully stop the gateway and Paper processes.
2. Build v0.2.0 and replace both the gateway JAR and Paper adapter JAR.
3. Configure the private Paper Minecraft port with `online-mode=false` and
   `enforce-secure-profile=false`.
4. Set `settings.connection-throttle: -1` in `bukkit.yml`, after confirming the
   backend port is private/firewalled.
5. Disable Velocity forwarding for the private Paper listener.
6. Verify the adapter `shardId` exactly matches the gateway route.
7. Start Paper, then the gateway, and join only through the gateway.
8. Confirm Paper `/list` shows the gateway player.
9. Confirm Paper logs a normal player join and a `CraftPlayer` implementation.
10. Run `/servermeshbackend` from the gateway client.
11. Confirm all proof booleans are true and the UUID/world/position are correct.
12. Move several blocks and rerun the command to confirm Paper sees the new location.
13. Run a simple external plugin command that explicitly requires a Bukkit `Player`.
14. Disconnect and confirm Paper `/list` no longer contains the player.
15. Reconnect and confirm exactly one backend player exists.
16. Repeat the established shard-offline/recovery tests to ensure the safe-hold and
    authority paths still work.

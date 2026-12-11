# Public player authentication and private Paper admission (PR #6)

ServerMesh is a Minecraft Java public gateway plus multiple private Paper
servers. The **public gateway** is responsible for verifying Mojang/Microsoft
Minecraft Java sessions. Paper stays `online-mode=false` so ServerMesh can
open synthetic short-lived backend sessions, but Paper must not independently
admit arbitrary offline-mode players.

## Public gateway: online-mode by default

The 0.2.6.x PR #6 gateway now enables Minestom's
`net.minestom.server.extras.MojangAuth` after `MinecraftServer.init()` and
before `server.start()`. This is Minestom's existing Minecraft Java
encrypted-login + Mojang session service implementation, **not a separate
HTTP username lookup**. A valid username alone or a client-supplied UUID does
not authenticate a player. The login-phase session response supplies the
verified Mojang profile ID/name, which Minestom uses to construct the public
Player before ServerMesh loads persisted state, issues Paper tickets or
performs handoffs. Failed session checks do not fall back to offline mode.

`gateway.json`:
```json
"playerAuthenticationMode": "mojang"
```

This defaults to `mojang` even if the key is missing from an older config.
This is a **behavior change**: offline/cracked clients can no longer join a
public ServerMesh gateway. Mojang session service access is required.

An explicit local development escape hatch is available only with a loopback
listener, never a wildcard or public address:

```json
"listenHost": "127.0.0.1",
"playerAuthenticationMode": "offline-local"
```

`offline-local` skips account verification and is unsafe for public use.
A reverse proxy or network port-forward could still expose a loopback listener:
do not forward this mode publicly. Any unknown mode or public offline bind
fails at startup rather than silently turning authentication off.

After a gateway restart, confirm the console prints:
```text
[gateway] public player authentication: Mojang online-mode REQUIRED (encrypted login + session verification; failures rejected)
```

## Private Paper adapters: one-use tickets only

When `backendPlayerSessions.enabled: true` (the existing default), both Paper
adapters now reject **all direct Minecraft logins without a ServerMesh ticket**
during `AsyncPlayerPreLoginEvent`. Previously only invalid synthetic-prefix
logins were rejected, while ordinary usernames could reach offline-mode Paper.
The join event also rejects players without an admission ticket as a secondary
check. Legitimate ServerMesh handoffs still use a short-lived synthetic
username, one-use ticket, profile replacement with the gateway player's UUID,
name and texture, and normal Bukkit `CraftPlayer` admission.

No new Paper configuration key is required. Keep:
```yaml
backendPlayerSessions:
  enabled: true
```

Paper must **remain** `online-mode=false` for its private ticketed sessions,
but its Minecraft port and the HTTP control port must be restricted to your
private trusted gateway network, **never public**. Bukkit event admission is
defense in depth; it does not replace firewall rules or authentication on the
control APIs.

## Hosted verification before merging

1. Stop Gateway, West and East before replacing JAR files, then start all
   three with JARs from the same PR #6 CI artifact.
2. Confirm gateway startup prints Mojang online-mode REQUIRED and both Paper
   adapters establish native TCP/control connections.
3. Connect with an authenticated Java Minecraft account. Verify successful
   public login and a real backend `CraftPlayer` with matching online UUID
   and username; verify inventory persistence and East/West handoff.
4. Try a client without a valid Mojang Java session: it must fail *before*
   first spawn or any persistent-state access. If Mojang's session service
   cannot be reached, authentication must fail closed. Do not test by
   intentionally disabling access to the production gateway.
5. From a trusted test host, attempt to connect **directly** to a private
   Paper Minecraft port with an ordinary username: it must be kicked for
   missing gateway admission. Never expose this port to the Internet.
6. Verify `offline-local` paired with `0.0.0.0` or a non-loopback IP aborts
   gateway startup, and unknown auth modes abort too.
7. Confirm the existing HTTP fallback and native TCP chunk paths still
   operate and no new slow-login stage appears unexpectedly.

## Scope and remaining security work

This change fixes **public player account authentication** and rejects
**unticketed direct Paper logins** in backend-player mode. It does **not**
authenticate/encrypt the existing JSON-lines control socket, encrypt the
native chunk socket, or authenticate every legacy HTTP node control route.
Those should remain on private firewalled interfaces and be treated as
separate hardening tasks. A successful Maven build alone does not prove a
real Mojang account/session round-trip or live Paper handoff.

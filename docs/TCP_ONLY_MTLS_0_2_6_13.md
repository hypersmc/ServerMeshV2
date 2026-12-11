# ServerMesh 0.2.6.13 — Strict internal TCP + TLS 1.3 mTLS

> **Updated for 0.2.6.14:** Normal container hosts no longer need to generate
> or upload certificates themselves. Follow
> [automatic mTLS enrollment](AUTO_MTLS_0_2_6_14.md) instead.
> The manual OpenSSL/keytool and environment-variable procedure below is
> retained solely for administrators explicitly choosing external PKI.

## What changed

**Breaking upgrade, DO NOT deploy into the old plaintext 0.2.6.12 mesh without
preparing certificates on ALL containers first.**

- Gateway now requires \`nodeTransport=tcp-only\`. The Gateway no longer
  constructs an HTTP node client or tries HTTP when TCP fails.
- Paper adapter no longer starts its separate HTTP API listener.
- Native **binary TCP** transfers full chunks. Persistent control **TCP**
  carries all ordinary node requests, replies, interaction mutations,
  workstation and inventory operations, player state, movement control,
  entity/position queries, prewarm, status and block/entity delta pushes.
- Every internal Gateway listening socket on the mesh transport port
  (default \`25700\`) is an **mTLS TLS 1.3** server socket. It requires a
  certificate from a configured trust CA for every shard, and validates the
  shard's immutable SPIFFE-style URI SAN against its \`shardId\`. Each
  shard verifies Gateway's CA, DNS/IP SAN *and* gateway role URI SAN.
- Bootstrap reuses this mTLS socket, and additionally checks the existing
  per-shard Bootstrap HMAC. Native chunks keep their existing HMAC as defense
  in depth. Neither HMAC replaces client certificates.
- Normal block placement/breaking returns a compact authoritative ACK:
  Paper no longer captures and JSON-serializes a full chunk for every
  ordinary mutation. Rare through-portal preview operations may explicitly
  request a snapshot. Paper's live TCP deltas keep Gateway's block view
  current and invalidate its cached chunk. TCP mutation timeouts **never**
  trigger an automatic retry.
- Paper's persistent control loop dispatches world operations to bounded
  worker queues and maintains its heartbeat read loop. Mutating operations
  are ordered; read-only queries can run concurrently.

**Important scope distinction:** The public Minecraft client→Gateway
connection is the normal Minecraft TCP protocol, not HTTP/TLS. Similarly,
the real Gateway→Paper \`CraftPlayer\` backend Minecraft connection uses
**vanilla Minecraft TCP, NOT mTLS yet**. Vanilla Paper cannot accept a TLS
handshake on its game listener. Encrypting/authenticating that additional
connection requires a separate mTLS game tunnel/proxy and secure routing.
Do not expose private Paper game ports to public networks. The above mTLS
enforcement covers **all ServerMesh-specific mesh control, data and
bootstrap sockets**, not the vanilla backend game socket.

## Prepare certificates on the SERVER (no PC installation)

On a trusted administrator shell on your host, with \`openssl\` and Java
\`keytool\` available, clone/build the repository and run:

~~~bash
bash scripts/generate-mesh-mtls.sh \
  /root/servermesh-certificates \
  10.128.200.2 \
  overworld-main-west overworld-main-east
~~~

Replace \`10.128.200.2\` with the Gateway's **actual private address used
by both Paper containers** (\`persistentTransport.gatewayHost\`). The
example address is arbitrary; do not copy it unless it is correct.

The script creates a private CA, a server certificate (\`gateway.p12\`)
containing IP/DNS SAN and \`URI:spiffe://servermesh/gateway\`, and one
client certificate per Paper shard (\`shard-overworld-main-west.p12\`, etc.)
containing \`URI:spiffe://servermesh/shard/<exact-shardId>\`.
The private \`truststore.p12\` contains the root CA and should be
distributed to each mesh container alongside its OWN identity P12.

**Immediately move \`ca.key\` to an offline, access-controlled CA backup.**
Never upload a CA private key to a Paper container, repository, or
Pterodactyl public file browser.

The generated \`store-password.txt\` is a private password for the PKCS12
stores. Make it available through each container's **private environment**;
never put the password into Java command arguments, Git, screenshots or
logs.

## Environment variables (Gateway, each Paper shard, and Bootstrap)

All internal Java processes must have four environment variables, referencing
files mounted INSIDE THEIR OWN CONTAINER:

~~~text
SERVERMESH_TLS_KEYSTORE=/home/container/mesh-secrets/identity.p12
SERVERMESH_TLS_KEYSTORE_PASSWORD=(private secret)
SERVERMESH_TLS_TRUSTSTORE=/home/container/mesh-secrets/truststore.p12
SERVERMESH_TLS_TRUSTSTORE_PASSWORD=(private secret)
~~~

Set these as private Pterodactyl startup variables, or Docker/Kubernetes
secrets, not embedded in \`gateway.json\` or \`config.yml\`.

- Gateway identity is \`gateway.p12\`.
- Paper West identity is \`shard-overworld-main-west.p12\`.
- Paper East identity is \`shard-overworld-main-east.p12\`.
- Every shard trusts the Gateway CA; Gateway trusts the shard CA. They may
  share the same root CA in small deployments but NOT private identities.
- \`SERVERMESH_BOOTSTRAP_SECRET\`, if Bootstrap is used, remains a separate
  unique per-shard credential.
- Configure each Paper's \`persistentTransport.gatewayHost\` with the exact
  DNS name or IP in Gateway's certificate SAN. Hostname verification is
  intentionally never disabled.

Use strict filesystem permissions, do not expose the private Gateway TCP
listener publicly, and treat any mounted identity/key as sensitive.

## Gateway settings — update the LIVE config, do not replace it

~~~json
{
  "nodeTransport": "tcp-only",
  "persistentTransportEnabled": true,
  "persistentTransportRequestReplyEnabled": true,
  "persistentTransportRequestReplyFallbackToHttp": false,
  "persistentTransportHealthFallbackToHttp": false,
  "persistentTransportUseForStreamingQueries": true,
  "persistentTransportUseForPrewarm": true,
  "persistentTransportUseForBlockMutations": true,
  "chunkSnapshotBinaryTransportEnabled": true
}
~~~

These are just the relevant fields, **not an entire gateway.json**. Keep
the existing \`shards\`, player authentication, routes, ports, bounds,
native chunk HMAC secret, etc. The obsolete HTTP-only options are not
honored as fallback in this release.

Each Paper \`plugins/ServerMeshPaperAdapter/config.yml\` requires:

~~~yaml
persistentTransport:
  enabled: true
  gatewayHost: 10.128.200.2   # replace with the real address
  gatewayPort: 25700
nativeChunkTransport:
  enabled: true
  sharedSecret: "(existing private native TCP HMAC secret)"
~~~

Keep each Paper's real shardId, world, boundaries and backend player port.
The HTTP controlPort may remain in the old config for migration
compatibility but **is not bound or used** by this adapter anymore.

Gateway refuses to start without valid TLS material or with HTTP mode
settings. Paper will disable the adapter when TLS material or required TCP
features are missing. Old and new transport peers cannot silently downgrade
to HTTP or plaintext TCP.

## Recommended deployment order

1. **Back up all Gateway/Paper configs and worlds.** Confirm current world
   profile remains disabled for mismatched East/West seeds.
2. Generate identities, mount **only** Gateway cert+trust in Gateway and
   each individual Paper cert+trust in its container. Confirm the
   certificate DNS/IP SAN matches the configured Gateway private host.
3. Stop East, West and Gateway together for this breaking transport
   change. Do not mix 0.2.6.12 and 0.2.6.13.
4. Update LIVE configs as above; then deploy matching 0.2.6.13 Gateway,
   Paper adapter and (if used) Bootstrap JARs.
5. Start Gateway first. It should log that the strict mTLS-only mesh listener
   started. Start Paper West/East next and verify mTLS HELLO/STATUS
   and native chunk connections independently for each.
6. Confirm no Paper HTTP API is listening on the old controlPort, and that
   packets and block interactions still work normally.
7. Test breaking/placing, inventories/workstations, entity motion, spawn,
   Nether portals, chunk loading, border handoff and restarts. Look for
   TCP queue saturation, \`outcome uncertain\` errors and heartbeat age.
8. Keep PR #6 in draft until CI **and** runtime regression tests succeed.
   If a rollback is needed, stop the entire mesh, restore matching old JARs
   and old configs, then restart; **never** partially mix versions.

## Operational risks and next improvements

- mTLS truststores authenticate peers and bind claimed shardId to
  the client certificate. Short-lived certificate rotation/revocation
  still needs operating procedures and security testing. The current
  implementation loads stores at process startup; rotate by coordinated
  restart.
- Gateway's shared JSONL socket still carries small control messages and
  occasional large inventory/workstation replies. Monitor head-of-line
  blocking. Consider a separate framed/bounded control lane for very
  large messages.
- A lost mutation reply is ambiguous. The client must reconcile against
  authoritative block deltas rather than blindly replay the action.
- Pterodactyl environment variable exposure and volume ownership are
  determined by the hosting panel and administrator. Protect them.
- Full end-to-end TLS for Minecraft's backend player session is **not**
  delivered in this milestone; use trusted private networking until a
  dedicated authenticated forwarding tunnel is implemented.

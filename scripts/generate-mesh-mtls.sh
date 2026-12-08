#!/usr/bin/env bash
# Generate a small private ServerMesh CA and TLS 1.3 identities for
# Gateway and Paper containers. Run on a trusted ADMIN host, not in an
# unprivileged/publicly exposed game container.
set -euo pipefail
umask 077

if [[ $# -lt 3 ]]; then
  echo "Usage: bash scripts/generate-mesh-mtls.sh NEW_OUTPUT_DIR GATEWAY_CONNECT_HOST SHARD_ID [SHARD_ID ...]" >&2
  echo "Gateway host MUST match the private DNS/IP used by Paper and Bootstrap." >&2
  exit 2
fi
out="$1"
gateway_host="$2"
shift 2
if [[ -e "$out" ]]; then
  echo "Refusing to overwrite an existing certificate directory: $out" >&2
  exit 1
fi
if ! [[ "$gateway_host" =~ ^[A-Za-z0-9._:-]+$ ]]; then
  echo "Invalid gateway host" >&2; exit 2
fi
for shard in "$@"; do
  if ! [[ "$shard" =~ ^[A-Za-z0-9_-]{1,128}$ ]]; then
    echo "Invalid shardId: $shard" >&2; exit 2
  fi
done
command -v openssl >/dev/null || { echo "openssl required" >&2; exit 1; }
command -v keytool >/dev/null || { echo "JDK keytool required" >&2; exit 1; }

mkdir -m 700 "$out"
export SERVERMESH_TLS_STORE_PASSWORD
SERVERMESH_TLS_STORE_PASSWORD="$(openssl rand -hex 24)"
printf '%s\n' "$SERVERMESH_TLS_STORE_PASSWORD" > "$out/store-password.txt"

openssl req -x509 -newkey rsa:3072 -sha256 -nodes -days 3650 \
  -subj "/CN=ServerMesh Private Mesh Root" \
  -addext "basicConstraints=critical,CA:TRUE" \
  -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout "$out/ca.key" -out "$out/ca.crt" >/dev/null 2>&1

keytool -importcert -noprompt -trustcacerts -storetype PKCS12 \
  -alias servermesh-root -file "$out/ca.crt" -keystore "$out/truststore.p12" \
  -storepass:env SERVERMESH_TLS_STORE_PASSWORD >/dev/null

issue_cert() {
  local name="$1" uri="$2" dns_or_ip="$3" purpose="$4"
  local san="URI:$uri"
  if [[ -n "$dns_or_ip" ]]; then
    if [[ "$dns_or_ip" =~ ^[0-9.]+$ || "$dns_or_ip" == *:* ]]; then
      san="IP:$dns_or_ip,$san"
    else
      san="DNS:$dns_or_ip,$san"
    fi
  fi
  openssl req -newkey rsa:3072 -nodes -sha256 \
    -subj "/CN=ServerMesh-$name" \
    -keyout "$out/$name.key" -out "$out/$name.csr" >/dev/null 2>&1
  {
    echo "basicConstraints=critical,CA:FALSE"
    echo "keyUsage=critical,digitalSignature,keyEncipherment"
    echo "extendedKeyUsage=$purpose"
    echo "subjectAltName=$san"
  } > "$out/$name.ext"
  openssl x509 -req -in "$out/$name.csr" -CA "$out/ca.crt" \
    -CAkey "$out/ca.key" -CAcreateserial -out "$out/$name.crt" \
    -days 397 -sha256 -extfile "$out/$name.ext" >/dev/null 2>&1
  openssl pkcs12 -export -inkey "$out/$name.key" -in "$out/$name.crt" \
    -certfile "$out/ca.crt" -out "$out/$name.p12" \
    -passout env:SERVERMESH_TLS_STORE_PASSWORD >/dev/null 2>&1
  rm -f "$out/$name.csr" "$out/$name.ext" "$out/$name.key"
}

issue_cert gateway "spiffe://servermesh/gateway" "$gateway_host" serverAuth
for shard in "$@"; do
  issue_cert "shard-$shard" "spiffe://servermesh/shard/$shard" "" clientAuth
done

echo "Generated mTLS identities and truststore in: $out"
echo "  gateway.p12: Gateway private certificate"
echo "  shard-<ID>.p12: ONE certificate per shard/container"
echo "  truststore.p12: CA trust (same file copied privately to all)"
echo "  store-password.txt: private PKCS12 password (never publish)"
echo "  ca.key: CA signing key; REMOVE from the running game host and protect offline"
echo "Distribute ONLY the required P12 files, truststore and password to each container."
echo "Each shard certificate must match its exact Paper shardId and Gateway route."

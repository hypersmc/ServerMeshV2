#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

version="$(tr -d '[:space:]' < VERSION)"
pom_version="$(sed -n '0,/<version>/{s:.*<version>\([^<]*\)</version>.*:\1:p}' pom.xml)"
if [[ -z "$version" || "$pom_version" != "$version" ]]; then
  echo "ServerMesh version mismatch: VERSION=${version:-missing}, pom.xml=${pom_version:-missing}" >&2
  exit 1
fi

echo "Building ServerMeshV2 ${version} without the Paper adapter (clean reactor build)"
mvn -DskipTests -pl '!servermesh-node-paper-adapter' clean package

echo "Built ServerMeshV2 ${version}:"
echo "  servermesh-gateway/target/servermesh-gateway-${version}.jar"
echo "  servermesh-node/target/servermesh-node-${version}.jar"

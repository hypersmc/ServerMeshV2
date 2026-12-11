#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

version="$(tr -d '[:space:]' < VERSION)"
pom_version="$(sed -n '0,/<version>/{s:.*<version>\([^<]*\)</version>.*:\1:p}' pom.xml)"
if [[ -z "$version" || "$pom_version" != "$version" ]]; then
  echo "ServerMesh version mismatch: VERSION=${version:-missing}, pom.xml=${pom_version:-missing}" >&2
  exit 1
fi

echo "Building ServerMeshV2 ${version} (clean reactor build)"
mvn -DskipTests clean package

bash scripts/collect-jars.sh

# Maven compile/tests alone cannot detect signature metadata that became
# invalid when signed dependencies were repackaged into executable fat JARs.
java scripts/VerifyShadedJars.java \
  dist/servermesh-gateway.jar \
  dist/servermesh-node-paper-adapter.jar \
  dist/servermesh-bootstrap.jar

echo "All deployable shaded JARs passed runtime signature verification."

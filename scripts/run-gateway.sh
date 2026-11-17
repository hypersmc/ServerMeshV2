#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version="$(tr -d '[:space:]' < VERSION)"
jar="servermesh-gateway/target/servermesh-gateway-${version}.jar"
if [[ ! -f "$jar" ]]; then
  echo "Missing $jar. Run ./scripts/build.sh first." >&2
  exit 1
fi
echo "Starting ServerMeshV2 gateway ${version} from $jar"
exec java -Dconfig=configs/gateway.json -jar "$jar"

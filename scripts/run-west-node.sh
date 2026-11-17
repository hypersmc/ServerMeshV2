#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version="$(tr -d '[:space:]' < VERSION)"
jar="servermesh-node/target/servermesh-node-${version}.jar"
if [[ ! -f "$jar" ]]; then
  echo "Missing $jar. Run ./scripts/build.sh first." >&2
  exit 1
fi
echo "Starting ServerMeshV2 west node ${version} from $jar"
exec java -Dconfig=configs/west-node.json -jar "$jar"

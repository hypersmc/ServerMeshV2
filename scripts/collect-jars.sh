#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

version="$(tr -d '[:space:]' < VERSION)"
mode="full"
if [[ $# -gt 1 ]]; then
  echo "Usage: bash scripts/collect-jars.sh [--without-paper]" >&2
  exit 2
fi
if [[ $# -eq 1 ]]; then
  if [[ "$1" != "--without-paper" ]]; then
    echo "Unknown option: $1" >&2
    exit 2
  fi
  mode="without-paper"
fi

modules="servermesh-gateway servermesh-node-paper-adapter servermesh-bootstrap"
if [[ "$mode" == "without-paper" ]]; then
  modules="servermesh-gateway servermesh-node servermesh-bootstrap"
fi

# Verify every expected build output exists before touching a previous dist/.
for module in $modules; do
  source_jar="$module/target/$module-$version.jar"
  if [[ ! -s "$source_jar" ]]; then
    echo "Missing or empty built JAR: $source_jar" >&2
    exit 1
  fi
done

mkdir -p dist
# dist/ is exclusively for deployment artifacts; never include Maven's original-*.jar.
find dist -maxdepth 1 -type f \( -name 'servermesh-*.jar' -o -name 'VERSION' -o -name 'SHA256SUMS' \) -delete
for module in $modules; do
  cp "$module/target/$module-$version.jar" "dist/$module.jar"
done
printf '%s\n' "$version" > dist/VERSION
(cd dist && sha256sum servermesh-*.jar > SHA256SUMS)

echo
echo "Ready-to-deploy ServerMesh $version JARs (dist/):"
for module in $modules; do
  echo "  dist/$module.jar"
done
echo "  dist/VERSION"
echo "  dist/SHA256SUMS"

#!/bin/sh
# Run from the repository root or a directory containing the read-only scripts tree.
set -eu
if command -v docker >/dev/null 2>&1 || command -v docker-compose >/dev/null 2>&1 ||
   [ -S /var/run/docker.sock ] || [ -n "${DOCKER_HOST:-}" ]; then
    echo 'This test needs a Docker-free process environment.' >&2
    exit 1
fi
jar=${1:-target/deprudder.jar}
version=$(java -jar "$jar" --version | cut -d' ' -f2)
printf '%s\n' "$version" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-preview(\.[0-9]+)?)?$' || exit 1
testroot=$(mktemp -d "${TMPDIR:-/tmp}/deprudder.XXXXXXXX")
export ASSET_DIR="$testroot/assets" PREFIX="$testroot/test install" VERSION="$version"
mkdir "$ASSET_DIR"
file="deprudder-$VERSION.jar"
cp "$jar" "$ASSET_DIR/$file"
(cd "$ASSET_DIR" && sha256sum "$file" > SHA256SUMS)
sh scripts/install.sh
ln -s "$(pwd)/scripts" "$testroot/scripts"
cd "$testroot"
java -cp "$ASSET_DIR/$file" scripts/RuntimeSmoke.java "$PREFIX/bin/deprudder"

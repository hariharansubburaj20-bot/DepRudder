#!/bin/sh
# Use only disposable prefixes. The v0.5.0 command retains its original name.
set -eu
candidate=$1
legacy=$2
version=$(java -jar "$candidate" --version | cut -d' ' -f2)
work=$(mktemp -d "${TMPDIR:-/tmp}/upgrade.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
export ASSET_DIR="$work/assets" PREFIX="$work/install here"
mkdir "$ASSET_DIR"
cp "$legacy" "$ASSET_DIR/devskipper-0.5.0.jar"
cp "$candidate" "$ASSET_DIR/deprudder-$version.jar"
(
    cd "$ASSET_DIR"
    echo '77d1b47dc0e5218749277ecf74e67f721c5bc80f18d9b2605185526ca530ab96  devskipper-0.5.0.jar' > SHA256SUMS
    sha256sum "deprudder-$version.jar" >> SHA256SUMS
)
VERSION=0.5.0 sh scripts/install.sh
test "$("$PREFIX/bin/devskipper" --version)" = "DevSkipper 0.5.0"
VERSION=$version sh scripts/install.sh
for name in deprudder devskipper; do
    test "$("$PREFIX/bin/$name" --version)" = "DepRudder $version"
done
# A failed reinstall must leave the existing working copy in place.
echo corrupt >> "$ASSET_DIR/deprudder-$version.jar"
if VERSION=$version sh scripts/install.sh; then exit 1; fi
test "$("$PREFIX/bin/deprudder" --version)" = "DepRudder $version"
VERSION=0.5.0 sh scripts/install.sh
rm "$PREFIX/bin/deprudder" "$PREFIX/lib/deprudder/deprudder-$version.jar"
test "$("$PREFIX/bin/devskipper" --version)" = "DevSkipper 0.5.0"
test ! -e "$PREFIX/bin/deprudder"
echo 'Linux upgrade, failed reinstall, rollback and uninstall passed.'

#!/bin/sh
set -eu
version=${VERSION:-0.5.0}
prefix=${PREFIX:-"$HOME/.local"}
printf '%s\n' "$version" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-preview(\.[0-9]+)?)?$' || exit 2
case "$version" in *[!0-9.preview-]*) exit 2 ;; esac
case "$prefix" in /*) ;; *) echo "PREFIX must be an absolute path." >&2; exit 2 ;; esac
base="https://github.com/hariharansubburaj20-bot/DepRudder/releases/download/v$version"
mkdir -p "$prefix/lib"
work=$(mktemp -d "$prefix/lib/.install.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
fetch_asset() {
    if [ -n "${ASSET_DIR:-}" ]; then
        cp "$ASSET_DIR/$1" "$work/$1"
    else
        curl --proto '=https' --proto-redir '=https' -fsSL "$base/$1" -o "$work/$1"
    fi
}

# Published tags retain their original asset names and command semantics.
fetch_asset SHA256SUMS
# sha256sum may mark binary inputs with an asterisk (e.g. Git Bash).
sed 's/ \*/  /' "$work/SHA256SUMS" > "$work/checksums"
if grep -Fq "  deprudder-$version.jar" "$work/checksums"; then
    product=DepRudder
    command=deprudder
    launchers="deprudder devskipper"
elif grep -Fq "  devskipper-$version.jar" "$work/checksums"; then
    product=DevSkipper
    command=devskipper
    launchers=devskipper
else
    echo 'Release manifest has no matching CLI JAR.' >&2
    exit 1
fi
jar="$command-$version.jar"
lib="$prefix/lib/$command"
managed_launcher() {
    [ -f "$1" ] && grep -Eqx '# (DepRudder|DevSkipper) launcher' "$1"
}
for name in $launchers; do
    launcher="$prefix/bin/$name"
    if [ -L "$launcher" ] || { [ -e "$launcher" ] && ! managed_launcher "$launcher"; }; then
        echo "Refusing to replace $launcher. Choose a different PREFIX." >&2
        exit 1
    fi
done
fetch_asset "$jar"
if command -v sha256sum >/dev/null 2>&1; then
    digest=$(sha256sum "$work/$jar")
else
    digest=$(shasum -a 256 "$work/$jar")
fi
grep -Fxq "${digest%% *}  $jar" "$work/checksums" || { echo 'SHA-256 mismatch. Nothing installed.' >&2; exit 1; }
[ "$(java -jar "$work/$jar" --version)" = "$product $version" ] || { echo 'Verify Java 21 and the release version.' >&2; exit 1; }
mkdir -p "$prefix/bin" "$lib"
if [ -e "$lib/$jar" ] || [ -L "$lib/$jar" ]; then
    cmp -s "$work/$jar" "$lib/$jar" || { echo "Unexpected file at $lib/$jar." >&2; exit 1; }
else
    mv "$work/$jar" "$lib/$jar"
fi
for name in $launchers; do
    cat > "$work/launcher" <<EOF
#!/bin/sh
# $product launcher
exec java -jar "\$(dirname "\$0")/../lib/$command/$jar" "\$@"
EOF
    chmod 755 "$work/launcher"
    mv -f "$work/launcher" "$prefix/bin/$name"
done
printf 'Installed %s\nAdd %s/bin to PATH and run %s --version.\n' "$prefix/bin/$command" "$prefix" "$command"

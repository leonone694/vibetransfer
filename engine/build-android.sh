#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
ndk=${RCLONE_ANDROID_NDK:?Point RCLONE_ANDROID_NDK at Android NDK r29}
go=${RCLONE_GO:-go}
version=v1.76.1
source_sum=h1:YreBBzOylSemPwtocvA9+Y1L3W6NbUrLoqqYk4MH2GY=
if [[ $("$go" env GOVERSION) != go1.26.4 ]]; then
    echo "Vibetransfer's rclone build uses Go 1.26.4." >&2
    exit 1
fi
if ! grep -q '^Pkg.Revision = 29\.' "$ndk/source.properties"; then
    echo "Vibetransfer's rclone build uses Android NDK r29." >&2
    exit 1
fi
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
cd "$scratch"
metadata=$("$go" mod download -json "github.com/rclone/rclone@$version")
source_dir=$(python3 -c '
import json, sys
module = json.load(sys.stdin)
assert module["Sum"] == sys.argv[1]
print(module["Dir"])
' "$source_sum" <<< "$metadata")
install -m 644 "$source_dir/go.mod" "$source_dir/go.sum" .
"$go" mod edit -module app.vibetransfer/engine -require "github.com/rclone/rclone@$version"
printf 'github.com/rclone/rclone %s %s\n' "$version" "$source_sum" >>go.sum
printf 'github.com/rclone/rclone %s/go.mod h1:GbtP+qvCYwfEvv+qAfLGqbsy3+rZpeFN6QHScEByfHc=\n' "$version" >>go.sum
cp "$root/engine/main.go" .
# SMB has no proxy option. Reuse rclone's own SOCKS dialer without editing the module cache.
cp -R "$source_dir" upstream
chmod -R u+w upstream
"$go" mod edit -replace github.com/rclone/rclone=./upstream
python3 "$root/engine/smb-overlay.py" "$scratch/upstream"
edition=${RCLONE_EDITION:-base}
case "$edition" in
    base) libs="$root/app/src/main/jniLibs" ;;
    standard|full)
        libs="$root/app/build/engines/$edition"
        cp "$root/engine/$edition.go" backends.go ;;
    *) echo "Unknown edition $edition" >&2; exit 1 ;;
esac

abis=("$@")
if (( ${#abis[@]} == 0 )); then abis=(arm64-v8a); fi
for abi in "${abis[@]}"; do
    case "$abi" in
        host-test)
            "$go" build -overlay=overlay.json -mod=mod -tags "noselfupdate,$edition" -o "$root/app/build/test-engine-$edition" .
            continue ;;
        arm64-v8a) arch=arm64; target=aarch64 ;;
        x86_64) arch=amd64; target=x86_64 ;;
        *) echo "Unsupported ABI $abi" >&2; exit 1 ;;
    esac
    out="$libs/$abi"
    mkdir -p "$out"
    GOOS=android GOARCH="$arch" CGO_ENABLED=1 \
        CC="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/$target-linux-android26-clang" \
        "$go" build -overlay=overlay.json -mod=mod -buildmode=pie -trimpath -tags "android,noselfupdate,$edition" \
        -ldflags "-s -w -X github.com/rclone/rclone/fs.Version=$version -extldflags=-Wl,-z,max-page-size=16384" \
        -o "$scratch/librclone.so" .
    install -m 755 "$scratch/librclone.so" "$out/librclone.so"
    sha256sum "$out/librclone.so"
done

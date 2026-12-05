#!/usr/bin/env bash
# Builds Syncthing for Gist for Android's automatic connections, and tests Gist's bridge to it.
#
#   build-syncthing.sh <syncthing source> <out dir> <abi>...
#
# Writes:
#   <out>/gistsync.aar                    Syncthing as a library with Gist's bridge
#                                         (shared/syncthing/gistsync) and Gist's Go core
#                                         (shared/core/gistcore), made with gomobile, for each
#                                         ABI: one Go runtime. The app calls it in its own process.
#   <out>/peer/<abi>/libsyncthingpeer.so  Syncthing's own program, for the emulator tests only:
#                                         the "other phone" they connect to (androidTest).
#
# The bridge is copied into Syncthing's source and built there, so it uses exactly that
# release's dependencies; the core (standard library only) is copied in next to it, without
# its tests. Before building, the core's Go tests run (against shared/core/vectors), then the
# bridge's against a stock Syncthing (SKIP_BRIDGE_TESTS=1 skips the bridge's).
#
# Needs Go (the version in Syncthing's go.mod), a JDK, the Android SDK and NDK
# (ANDROID_HOME, and ANDROID_NDK_LATEST_HOME or ANDROID_NDK_HOME, as on GitHub's runners).
# gomobile is pinned to the commit in shared/syncthing/gomobile.version.
#
# -checklinkname=0: on Android, Syncthing lists network interfaces with
# github.com/wlynxg/anet, which links to Go's net internals; Go 1.23+ refuses that unless told.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
src="$(cd "$1" && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
shift 2
export ANDROID_NDK_HOME="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}}"
bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
api=29 # Gist's minSdk
version="$(git -C "$src" describe --tags --exact-match 2>/dev/null || echo unknown-dev)"
mobile="$(tr -d '[:space:]' < "$repo/shared/syncthing/gomobile.version")"
tags=noupgrade,noassets
ldflags="-s -w -checklinkname=0 \
	-X github.com/syncthing/syncthing/lib/build.Version=$version \
	-X github.com/syncthing/syncthing/lib/build.Stamp=$(git -C "$src" log -1 --format=%ct) \
	-X github.com/syncthing/syncthing/lib/build.User=gist \
	-X github.com/syncthing/syncthing/lib/build.Host=github-actions \
	-X github.com/syncthing/syncthing/lib/build.Tags=$tags"

echo "Testing Gist's Go core"
# -checklinkname=0 as in the library: androidpidfd reaches into os (see that package).
(cd "$repo/shared/core" && go vet ./... && go test -count=1 -ldflags=-checklinkname=0 ./...)

rm -rf "$src/gistsync" "$src/gistcore" "$src/_gistcore"
cp -R "$repo/shared/syncthing/gistsync" "$src/gistsync"
# The core is its own module (gist.dev/core: the gistcore facade over its domain packages),
# added to Syncthing's as a local replacement (an absolute path: gomobile works in a temporary
# folder), without its tests and test files. The leading underscore keeps it out of Syncthing's
# ./... patterns.
mkdir "$src/_gistcore"
cp -R "$repo/shared/core/." "$src/_gistcore/"
find "$src/_gistcore" -name '*_test.go' -delete
rm -rf "$src/_gistcore/vectors"
(cd "$src" && go mod edit -require=gist.dev/core@v0.0.0 -replace="gist.dev/core=$src/_gistcore")
cd "$src"
export PATH="$(go env GOPATH)/bin:$PATH"
go install "golang.org/x/mobile/cmd/gomobile@$mobile" "golang.org/x/mobile/cmd/gobind@$mobile"
go get "golang.org/x/mobile@$mobile"

if [[ "${SKIP_BRIDGE_TESTS:-}" != "1" ]]; then
	echo "Testing the bridge (Syncthing $version)"
	go build -trimpath -tags "$tags" -o "$src/_peer" ./cmd/syncthing
	GISTSYNC_PEER="$src/_peer" go test -count=1 -v -timeout 10m -tags "$tags" ./gistsync
fi

targets=()
for abi in "$@"; do
	goarm=""
	case "$abi" in
		arm64-v8a) goarch=arm64; cc="aarch64-linux-android$api-clang" ;;
		x86_64) goarch=amd64; cc="x86_64-linux-android$api-clang" ;;
		*) echo "Unknown ABI $abi" >&2; exit 1 ;;
	esac
	targets+=("android/$goarch")
	echo "Building Syncthing $version's program for the tests ($abi)"
	mkdir -p "$out/peer/$abi"
	CGO_ENABLED=1 GOOS=android GOARCH="$goarch" CC="$bin/$cc" \
		go build -trimpath -tags "$tags" -ldflags "$ldflags" -o "$out/peer/$abi/libsyncthingpeer.so" ./cmd/syncthing
done

echo "Building Syncthing $version for Gist ($(IFS=,; echo "${targets[*]}"), gomobile $mobile)"
gomobile init
rm -f "$out/gistsync.aar"
gomobile bind -target "$(IFS=,; echo "${targets[*]}")" -androidapi "$api" -trimpath -tags "$tags" \
	-ldflags "$ldflags" -o "$out/gistsync.aar" ./gistsync gist.dev/core/gistcore
unzip -l "$out/gistsync.aar"

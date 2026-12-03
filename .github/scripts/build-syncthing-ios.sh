#!/usr/bin/env bash
# Builds Syncthing for the iPhone app: Gistsync.xcframework, a static library with Gist's bridge
# (shared/syncthing/gistsync, the same one Android uses), Syncthing, and Gist's Go core
# (shared/core/gistcore, its calls named Gistcore…), for iPhones and the simulator.
#
#   build-syncthing-ios.sh <syncthing source> <out dir>
#
# Syncthing goes in as a library, made with gomobile, as on Android (build-syncthing.sh, which
# also runs the bridge's Go tests). The bridge is copied into Syncthing's own
# source and built there, so it uses exactly that release's dependencies (and the replace
# directives in its go.mod). Needs macOS with Xcode, and Go (the version in Syncthing's go.mod).
# gomobile is pinned to the commit in shared/syncthing/gomobile.version.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
src="$(cd "$1" && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
version="$(git -C "$src" describe --tags --exact-match 2>/dev/null || echo unknown-dev)"
mobile="$(tr -d '[:space:]' < "$repo/shared/syncthing/gomobile.version")"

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
gomobile init

echo "Building Syncthing $version for iOS (gomobile $mobile)"
rm -rf "$out/Gistsync.xcframework"
gomobile bind -target ios,iossimulator -iosversion 17.0 -trimpath -tags noupgrade,noassets \
	-ldflags "-s -w \
		-X github.com/syncthing/syncthing/lib/build.Version=$version \
		-X github.com/syncthing/syncthing/lib/build.Stamp=$(git log -1 --format=%ct) \
		-X github.com/syncthing/syncthing/lib/build.User=gist \
		-X github.com/syncthing/syncthing/lib/build.Host=github-actions \
		-X github.com/syncthing/syncthing/lib/build.Tags=noupgrade,noassets" \
	-o "$out/Gistsync.xcframework" ./gistsync gist.dev/core/gistcore
du -sh "$out/Gistsync.xcframework"

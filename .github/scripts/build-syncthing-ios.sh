#!/usr/bin/env bash
# Builds Syncthing for the iPhone app: Gistsync.xcframework, a static library with Gist's small
# wrapper (ios/Syncthing/gistsync) and Syncthing in it, for iPhones and the simulator.
#
#   build-syncthing-ios.sh <syncthing source> <out dir>
#
# iOS doesn't let an app run a program of its own (Android's build-syncthing.sh makes one), so
# Syncthing goes in as a library, made with gomobile. The wrapper is copied into Syncthing's own
# source and built there, so it uses exactly that release's dependencies (and the replace
# directives in its go.mod). Needs macOS with Xcode, and Go (the version in Syncthing's go.mod).
# gomobile is pinned to the commit in ios/Syncthing/gomobile.version.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
src="$(cd "$1" && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
version="$(git -C "$src" describe --tags --exact-match 2>/dev/null || echo unknown-dev)"
mobile="$(tr -d '[:space:]' < "$repo/ios/Syncthing/gomobile.version")"

rm -rf "$src/gistsync"
cp -R "$repo/ios/Syncthing/gistsync" "$src/gistsync"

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
	-o "$out/Gistsync.xcframework" ./gistsync
du -sh "$out/Gistsync.xcframework"

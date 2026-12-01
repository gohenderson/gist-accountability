# Syncthing on the iPhone

Automatic connections run Syncthing inside Gist, on Android (`SyncthingEngine.kt`,
`EasyConnect.kt`) and on the iPhone. This is how the iPhone does it, and what was found out
first (an experiment, before automatic connections were built on it).

## How it's built

- **As a library**, the same way Android does it: Syncthing is linked into Gist as
  `Gistsync.xcframework`, a static library made with gomobile, with Gist's bridge
  (`shared/syncthing/gistsync`, the same Go package Android uses; see
  `shared/syncthing/README.md`).
- **Called directly.** `SyncthingAPI` (GistCore) calls the bridge through its
  `SyncthingBridge` protocol (`GistsyncBridge` in the app), the same calls as
  `SyncthingEngine.kt`, and `EasyConnect.swift` follows `EasyConnect.kt` call for call.
  Syncthing's GUI and REST API are off, so nothing listens on the phone between Gist and
  Syncthing, and there's no plain-HTTP exception in App Transport Security. (Until
  December 2026 both apps used its REST API on 127.0.0.1 with a key made new for each run.)
- **Reports off:** usage reports declined (`urAccepted = -1`), crash reports off, no upgrade
  checks (`STNOUPGRADE`, `noupgrade` tag, no releases URL), no Default Folder.
- **CI** (`.github/workflows/ios.yml`, job "Syncthing for iOS") clones Syncthing at the
  release in `android/syncthing.version` (the same as Android's), copies the bridge into its
  source tree (so it builds with exactly that release's dependencies and replace directives),
  and runs `gomobile bind` (gomobile pinned in `shared/syncthing/gomobile.version`) with
  `.github/scripts/build-syncthing-ios.sh`. The result is cached by Syncthing version, the
  script and the bridge, and handed to the app and UI test jobs as the `syncthing-ios`
  artifact. The bridge's Go tests run in Build: Android.
- **The app** builds with it when the project is generated with `GIST_SYNCTHING=YES`
  (`ios/syncthing.yml`: links the framework and `libresolv`, sets the `GIST_SYNCTHING`
  compile flag, and adds the Local Network usage text, for Syncthing finding devices).
  Without it (`xcodegen generate` alone), Gist builds without automatic connections.

## Automatic connections

`EasyConnect.swift` in GistCore is Android's `EasyConnect.kt`: the same offers, tags, setup
folders, previews, answers and folder ids, tested against a Syncthing that answers its API
from memory (`EasyConnectTests`, there's only one Syncthing per process, so no two-engine
test). `AutoConnections.swift` runs it: while automatic connections are on and Gist is open,
every 3 seconds it lets in the devices open codes were shown to, finishes a join waiting for
its folder and syncs every profile; going to the background it keeps on for about 20 seconds
and asks iOS for a background refresh (`dev.gist.checkin.sync`, about every 15 minutes at
best, when iOS decides). At each start Syncthing is told its folders' paths again, since the
app's container moves.

## Trying it

- **By hand:** Settings → **Syncthing** (debug builds only, as on Android) starts and stops
  it, and shows how long it took to start, Gist's memory, and this iPhone's device ID.
- **With a Pixel:** make an automatic connection on the Connections page, each way (the
  checklist is in TESTING.md, "Connections with an Android phone"), and note the iPhone's
  start time, memory and battery here.

## Results

From CI on PR #119 (Syncthing v2.1.7, Go 1.26, gomobile `47699113`, macOS 26 runners).

| What | Result |
|---|---|
| Builds with gomobile from Syncthing's release source | ✅ about 10 minutes, then cached |
| Starts inside Gist | ✅ `testSyncthingStartsAndShowsItsDeviceID` starts it, reads the device ID back, and stops it (through the REST API until Dec 2026; through the bridge since) |
| Gistsync for iPhones (arm64, static, before linking) | 39 MB (simulator slice, arm64 and x86_64: 77 MB) |
| Gist's program, Release for iPhones | 38 MB (Syncthing is nearly all of it) |
| Gist.ipa | 13 MB (2.1 MB before) |
| Start time on CI's simulator | 0.2–0.3 s (the first start also makes its keys) |
| Gist's memory on CI's simulator, Syncthing running | 71–77 MB |
| On an iPhone: start time, memory, battery while open | not measured yet (needs the phone) |
| A Pixel reaches it with an automatic code | not tested yet (needs both phones) |
| What keeps running in the background | expected: nothing (see below); to confirm on the phone |

Building notes:

- gomobile needs `golang.org/x/mobile` in Syncthing's module, and adding it raises a few
  `golang.org/x/*` modules Syncthing uses (crypto, net, sys, text and tools by a minor
  version or two) to what x/mobile needs. Syncthing's own code is the release's, unchanged.
  An older x/mobile could avoid the raise if it ever matters.
- Nothing else was needed: no `-checklinkname=0` (that's for Android's network-interface
  library), and the `noassets` tag leaves out the web GUI (Gist has its own pages).

## What we know already

- **Background:** Syncthing runs in Gist's process, so it stops when iOS suspends Gist, a few
  seconds after you leave it (Sushitrain has the same limit). Automatic connections on the
  iPhone sync while Gist is open, plus short background windows (BGAppRefreshTask), as
  agreed (decision 4 in the plan).
- **Finding devices:** global discovery and relays work as on Android, so phones on
  different networks find each other. Local discovery (broadcasts on the same Wi-Fi) is
  expected not to work: iOS keeps broadcasts and multicast to apps with Apple's multicast
  entitlement, which a sideloaded build doesn't have. Phones on the same Wi-Fi should still
  connect, through global discovery or a relay. To confirm on the phone.
- **The container moves:** an iPhone app's folder path changes between installs, so folder
  paths given to Syncthing have to be set again at each start (Sushitrain does this too).
  Gist sets them from its `docs:` locations every time it starts Syncthing.

## Verdict

**Go**, and built. Syncthing builds for iOS from the same release as Android, starts in a
fraction of a second inside Gist, and Gist calls it directly through the bridge both apps share. The cost is size (Gist.ipa
from 2 to 13 MB, accepted) and that it only runs while Gist is open or iOS gives it a
background refresh. Still to do on real phones: the checks in "Trying it" above.

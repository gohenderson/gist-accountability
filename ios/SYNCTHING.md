# Syncthing on the iPhone

Automatic connections on Android run Syncthing inside Gist (`SyncthingEngine.kt`,
`EasyConnect.kt`). This is the experiment to find out whether the iPhone app can do the same,
before building automatic connections on it (phase 6 of `claude/ios-catch-up-plan.md`).

## How it's built

- **As a library.** iOS doesn't let an app run a program of its own, so instead of Android's
  `libsyncthing.so` program, Syncthing is linked into Gist: `Gistsync.xcframework`, a static
  library made with gomobile.
- **The wrapper** (`ios/Syncthing/gistsync/gistsync.go`) is ours: `Start(home, apiKey, port)`,
  `Stop()`, `Version()`, `DeviceID()`, `Running()`. It starts Syncthing the way `syncthing
  serve` does (`cmd/syncthing/main.go`), modelled on Sushitrain's SushitrainCore
  (github.com/pixelspark/sushitrain, MPL 2.0), but keeps Android's arrangement: Gist talks to
  Syncthing only through its REST API on 127.0.0.1, with a key made new for each run. So the
  Swift side (`SyncthingAPI` in GistCore) makes the same calls with the same JSON as
  `SyncthingEngine.kt`, and phase 6 can port `EasyConnect` call for call.
- **Reports off:** usage reports declined (`urAccepted = -1`), crash reports off, no upgrade
  checks (`STNOUPGRADE`, `noupgrade` tag, no releases URL), no Default Folder.
- **CI** (`.github/workflows/ios.yml`, job "Syncthing for iOS") clones Syncthing at the
  release in `android/syncthing.version` (the same as Android's), copies the wrapper into its
  source tree (so it builds with exactly that release's dependencies and replace directives),
  and runs `gomobile bind` (gomobile pinned in `ios/Syncthing/gomobile.version`) with
  `.github/scripts/build-syncthing-ios.sh`. The result is cached by Syncthing version and the
  script, and handed to the app and UI test jobs as the `syncthing-ios` artifact.
- **The app** builds with it when the project is generated with `GIST_SYNCTHING=YES`
  (`ios/syncthing.yml`: links the framework and `libresolv`, sets the `GIST_SYNCTHING`
  compile flag, allows local networking for the API, and adds the Local Network usage text).
  Without it (`xcodegen generate` alone), Gist builds as before and the experiment is hidden.

## Automatic connections (phase 6)

`EasyConnect.swift` in GistCore is Android's `EasyConnect.kt`: the same offers, tags, setup
folders, previews, answers and folder ids, tested against a Syncthing that answers its API
from memory (`EasyConnectTests`, there's only one Syncthing per process, so no two-engine
test). `AutoConnections.swift` runs it: while automatic connections are on and Gist is open,
every 3 seconds it lets in the devices open codes were shown to, finishes a join waiting for
its folder and syncs every profile; going to the background it keeps on for about 20 seconds
and asks iOS for a background refresh (`dev.gist.checkin.sync`, about every 15 minutes at
best, when iOS decides). At each start Syncthing is told its folders' paths again, since the
app's container moves.

## Trying it (phase 5)

Settings → **Syncthing** (debug builds only, as on Android) starts and stops it by hand. The
steps below were phase 5's experiment page; automatic connections now do them from the
Connections page:

1. **Start**: Syncthing starts inside Gist; the page shows how long it took, Gist's memory,
   and this iPhone's device ID (and its QR code).
2. **Reach an automatic code…**: on the Pixel, Connections → New connection → It's my device
   (or Another person) → Create → Automatic, and scan its code. The iPhone does what Android's
   scanning side does first (`EasyConnect.reach`): names itself with the code's tag, adds the
   Pixel, and shares the setup folder with it. The Pixel accepts it (the tag proves it has the
   code), shares its preview, and the iPhone shows what it says it is.
3. **Not this one (ends the test)** writes the "no" answer the Pixel waits for, so it cancels
   its code; **Drop it** just forgets the setup.

## Results

From CI on PR #119 (Syncthing v2.1.7, Go 1.26, gomobile `47699113`, macOS 26 runners).

| What | Result |
|---|---|
| Builds with gomobile from Syncthing's release source | ✅ about 10 minutes, then cached |
| Starts inside Gist, and its API answers on 127.0.0.1 | ✅ `testSyncthingStartsAndShowsItsDeviceID` starts it, reads the device ID back through the API, and stops it |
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
  Phase 6 sets them from Gist's `docs:` locations every time it starts Syncthing.

## Go / no-go for phase 6

**Go, pending the phone tests.** Syncthing builds for iOS from the same release as Android,
starts in a fraction of a second inside Gist, and answers the same REST API, so phase 6 can
port `EasyConnect` call for call. The cost is size (Gist.ipa from 2 to 13 MB) and that it
only runs while Gist is open. Before phase 6: run "Trying it" above on the iPhone with the
Pixel, and note the iPhone's start time, memory and battery here.

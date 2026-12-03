# Syncthing's bridge (both apps)

Automatic connections run Syncthing inside Gist, on Android and on the iPhone, as a library
with this small Go package, `gistsync`. Both apps call its functions directly, in their own
process. Syncthing's web GUI and REST API are off, so there's no local port, key or HTTP
between Gist and Syncthing. Only Syncthing's connections to other devices remain (its sync
protocol over TLS, discovery and relays).

## How it's built

- **From Syncthing's own source**, at the release in `android/syncthing.version`, unchanged.
  CI copies `gistsync/` into Syncthing's source tree and builds it there, so it uses exactly
  that release's dependencies, and can reach Syncthing's packages as one of its own.
- **With Gist's Go core** (`shared/core`, its own module `gist.dev/core`, see its README),
  added to Syncthing's module as a local replacement and bound with the bridge
  (`gist.dev/core/gistcore`), so both apps have one Go runtime.
- **gomobile** (pinned in `gomobile.version`) makes:
  - Android: `gistsync.aar` (`libgojni.so` per ABI, plus its Java class `gistsync.Gistsync`),
    by `.github/scripts/build-syncthing.sh`;
  - iPhone: `Gistsync.xcframework`, by `.github/scripts/build-syncthing-ios.sh`.

  Adding `golang.org/x/mobile` raises a few `golang.org/x/*` modules Syncthing uses by a minor
  version.
- **Tests** (`gistsync_test.go`) run in Build: Android's Syncthing job before the library is
  built: see [TESTING.md](../../TESTING.md#syncthings-bridge).

## The calls

The same calls the apps used to make over Syncthing's REST API. Collections come back as JSON
text, because gomobile passes strings, not lists or maps.

| Call | What it does |
|---|---|
| `Start(home, tmp)`, `Stop()`, `Running()`, `Home()` | Runs Syncthing with its keys, settings and database in `home`, as `syncthing serve` does, with the GUI off and reports off. There's one per process: another `home` is refused while it runs. |
| `DeviceID()`, `Version()`, `Status()`, `RecentLog(n)` | Who it is, its release, its memory and uptime, and the end of its log. |
| `SetOptions(json)`, `SetName(name)` | Changes options by Syncthing's option keys; names this device. |
| `Devices()`, `AddDevice(id, name, addresses)`, `RemoveDevice(id)` | Known devices; add or forget one. |
| `Folders()`, `ShareFolder(id, label, path, devices)`, `SetFolderPath(id, path)`, `RemoveFolder(id)` | Folders, with their devices (not this one); add one or share it with more devices; move it; stop sharing it. |
| `PendingDevices()`, `PendingFolders()`, `Connected()` | Who asked to connect, which folders are offered, who's connected now. |
| `Completion(folder, device)`, `Scan(folder)` | How much of a folder a device has; look at a folder now. |

`Start` follows `cmd/syncthing`'s `serve`, modelled on Sushitrain's SushitrainCore
(github.com/pixelspark/sushitrain, MPL 2.0). It uses `lib/syncthing`'s `App` and its
`Internals` (the part of Syncthing meant for apps that embed it, not yet promised stable), and
Syncthing's internal database package for pending devices. A Syncthing release can change
these, so a version bump may need small changes here; the tests show where.

## Trade-off

Syncthing runs in Gist's process. A rare fatal error in it ends Gist too. On Android that
includes an alarm ringing at that moment (alarms already set still ring). On the iPhone it
was already so.

## Licence

Gist's bridge is GPL v3 or later, like Gist. Syncthing is MPL 2.0, which allows building it
together with it.

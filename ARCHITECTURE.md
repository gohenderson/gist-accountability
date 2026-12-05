# Architecture

How Gist is put together, for anyone reading or changing the code. To build it, see
[BUILDING.md](BUILDING.md).

## Design choices

- **Platform APIs only.** No AndroidX, no Google Play services, no Compose. Layouts are
  built in Kotlin code with a few small helpers (`Ui.kt`). That keeps the APK small and
  the dependency list to two libraries (ZXing and SnakeYAML Engine), and it means nothing
  needs Google's servers.
- **Online only for Easy Connect.** Gist's own code never opens a network connection; the
  internet permission is for Syncthing (`SyncthingEngine`, `SyncthingService`), which runs
  inside Gist's own process while Easy Connect is on. It's a library with Gist's bridge
  (`shared/syncthing/gistsync`, the same one the iPhone app uses), built by CI with gomobile
  (`build-syncthing.sh`) into `gistsync.aar` and packaged as `lib/<abi>/libgojni.so`
  (arm64-v8a in release builds; also x86_64 in debug builds, for the emulator). Gist calls
  the bridge's functions directly: Syncthing's GUI and REST API are off, so there's no local
  port, key or HTTP between them. `EasyConnect` (in the core) works against the `Syncthing`
  interface, which the core's tests implement in memory and the emulator tests with Syncthing's own program as the other phone. Location uses Android's own `LocationManager` proximity
  alerts. Text-to-speech uses whatever engine the phone has. Scanning decodes on the
  device.
- **Alarms are alarm clocks.** Every ring is scheduled with
  `AlarmManager.setAlarmClock`. That's exact, survives Doze, and lets the ringing service
  start from the background. Place and running triggers ring through a one-off alarm
  clock alarm for the same reason.
- **One SQLite database.** Everything lives in `gist.db` (Android's own `SQLiteDatabase`,
  no ORM), one file for every profile, each row under its profile's id. Check-ins and
  tasks are rows, with their triggers, steps, questions and shares in tables of their
  own; results are a row per check-in, day and time with a row per answer; the waiting
  list and deletions have tables too. Settings and the bookkeeping for syncing
  (connections, devices, the Gist folder) are typed key-value rows, read through a
  `SharedPreferences`-shaped class. Versions before the database kept all this in
  preferences files; the first open imports them, in one transaction, then deletes them.
  The iPhone app has the same tables ([below](#the-iphone-app)), both checked against
  `shared/db/schema.sql`.
  Backups, and what goes to your other devices and connections, are still the same JSON
  (written as YAML for backups, through `Yaml.kt`). Background photos and video, and
  voice clips, are files in the app's private storage.
- **Device status from the folder, not from Syncthing.** How far behind each of your devices
  is comes from its read receipt (`from-<side>/read.json`) against this device's last change
  number, and "heard from" from the newest file in its `from-<side>/` folder (Syncthing keeps
  files' times as the writer set them). Syncthing's own "last seen" only knows the devices it
  talks to directly, and a manual connection has none, so this works the same for a chain of
  devices and for both kinds of connection (`Devices.status`, `LinkProtocol.lastHeard`).
- **Starting My devices over.** A device that stopped syncing leaves the folder's group
  marker (`gist-devices.json`) behind. Making My devices again clears the leftovers when no
  other device has a hello there (`Devices.othersIn`), or asks first; `Devices.startOver`
  deletes Gist's files (not dot files, which belong to the sync app) and sets up a new group.
  A device whose group id no longer matches the marker leaves at its next sync, keeping its
  data, and stops sharing its automatic folder.
- **Connections kept elsewhere go with their device.** Each device's sync keeps only the
  connections whose home is one of the devices still in (`Connections.keepRemoteOnlyFrom`),
  and leaving forgets them all, so a connection whose home left or was removed doesn't stay
  listed with no way to remove it.
- **Stopping syncing, then unsharing.** Leaving removes this device's files first; an
  automatic folder is unshared about 20 seconds later (after a scan), so the deletions reach
  the other devices and they stop listing it.
- **Notes are check-ins that never ring.** A note is a `Checkin` with `note` set (`is_note`
  in the database, `"note": true` in JSON), made with no triggers or steps and the alarm off,
  so everything that schedules or counts check-ins already leaves it alone; the start page
  lists it on its own tab (`Store.onTab`, `StartTab.notes`) and its page shows only its
  details. A check-in points to a note by id (`seeNote`; `note_id`); for one from a
  connection, the id is theirs, so it's looked up among what that connection shares
  (`Notes.of`). Older apps see a note as a check-in that's off, with no times.
- **Comments are their own rows, not part of a check-in** (`Comments.kt`, `Comments.swift`,
  table `comment`, database version 3). Each is on a *thread*: your check-in's id, or
  `<connection id>/<their id>` for something a connection shares (the same for the shared
  card and the copy you added, through `linkedFrom`). They go to your devices as `k:<id>`
  items (the later change wins; a deletion is a blank tombstone, so it spreads) and to people
  as `~c:<id>` items, saying whether they're on the sender's thing (`"item": "sender"`) or the
  receiver's (`"you"`). On your own thing you pass on every comment on it, so everyone it's
  shared with sees one thread; on theirs you send only yours. A comment only ever changes
  through the side it came from (`via`), one on your thing is only taken if that thing is
  shared with the sender, and yours (`mine`) never change from outside. "New" goes by when a
  comment reached this device (`got_at`) against when you last opened the thread here (a
  device setting). Items starting with `~` are never check-ins (`Connections.shared`).
  Backups carry a check-in's comments with its history (`comments:` by check-in id,
  version 6); importing merges them by id (new ids on a copy) and marks them seen.
- **Full-screen descriptions** (`DescriptionActivity`; iOS `DescriptionViews.swift`): the
  edit page's box is a few lines that scroll inside a scrolling page, which is hard to drag,
  so a long description is edited (or read) on a page where the text is all there is. A
  card's **Show all** appears only when its few lines cut the description short (measured
  after layout).
- **Diagnostics** (`DiagnosticsActivity`, `DiagnosticsView`): developer mode is a device
  setting (Android: the `~device` namespace in gist.db; iOS: UserDefaults). CPU use comes
  from the process's CPU time between one-second samples (`Process.getElapsedCpuTime`;
  `getrusage`); memory from PSS and the heaps (Android) or the footprint and
  `os_proc_available_memory` (iOS); Syncthing's from its `/rest/system/status`.
- **Profile pictures travel with the data.** To your devices as the item `p:picture`
  (`{"jpg", "at"}`, the later change wins, an empty one removes it); to each person as
  `~picture` among what you share with them, so their copy (and your other devices', which
  carry what a connection shares) shows it on your card. Each side keeps a JPEG copy so the
  same bytes go out every time, and only changes are published.
- **The alarm screen has its own task** (`taskAffinity` in the manifest). It shows over
  the lock screen, and closing it never disturbs whatever Gist screen was open.
- **Logic is kept testable, in its own module.** `android/core` is plain Kotlin with no
  Android in it: the models, scheduling (`AlarmPlan`), triggers, run detection, scores,
  grouping, repeat rules, steps, the library, text, the YAML format, the database and
  `Store`, comments, backups, connections (the sync folder protocol, keys and invites) and
  your devices (with their media). Its tests run on the JVM in seconds (`:core:test`), the database ones on a
  desktop SQLite; the app uses it like a library, in the same package.
  - **The platform comes in through small interfaces** (`Sql.kt`, `Backup.kt`): `Sql` (the
    database: Android's SQLite on the phone, through `Db`), `Prefs` (typed settings;
    Android's code reads them as `SharedPreferences` through `SharedPrefs`), `Clock` (now,
    which the tests set), `MediaFiles` (a check-in's photos, video and clip:
    `BackgroundFiles`) and `Alarms` (`PhoneAlarms`), `LinkFolder` (a sync folder: a path,
    `FileFolder`, or a picked folder, `SafFolder`) and `Host` (what connections and your
    devices ask of the phone: alarms, notifications, the profile's picture, the media folder,
    this device's name and model, stopping ringing for an answer made elsewhere, and
    automatic connections: `PhoneHost`). `Store(context)`, `Comments(context)`,
    `Backup(context)`, `Connections(context)` and `Devices(context)` make them for the
    context's profile.
  - **The big screens' logic is there too:** doing a check-in (`CheckingIn`), what an
    alarm does when it goes off (`Ringing`) and the edit pages' rules (`CheckinEdits`).
  - **Moving to a shared core in Go** (`shared/core`, plan in its README, how the apps talk
    to it in its CONTRACT.md). Gist's rules go in plain-Go domain packages (`days`,
    `links`, …) with no gomobile in them; `gistcore` is the thin facade gomobile binds,
    which only converts types. It's built in the same gomobile library as Syncthing's bridge (`gistsync.aar`,
    `Gistsync.xcframework`): one Go runtime per app. On Android 10 and 11 the system ends an
    app that tries pidfd calls, which Go's `os` does before starting a process (Syncthing
    does, at load); `androidpidfd`, imported first by `gistcore`, turns them off. Pieces move one at a time, each checked
    by shared test files (`shared/core/vectors`) that the Go, Kotlin and Swift cores all
    pass. Until a piece has matched for a release, both cores have it and `GoCore.pick`
    (core, `GoCore.kt`) chooses: release builds use Kotlin; debug builds run both, use
    Kotlin's answer and keep any difference for Diagnostics (`GoCoreLog`), and a difference
    fails the emulator test that caused it. The app sets this up at start (`GistApp`,
    `GoCoreOnPhone`); the library loads on the first call, and Diagnostics shows how long
    that took and how long recent alarms took to sound (`AlarmTiming`). Moved so far: `Days`
    (the 4 AM day roll, the last n days) and connections' keys, codes and previews
    (`LinkCrypto`, `LinkInvite(s)`, `Handshake`, `ConnectPreview`: ECDH and HKDF, sealed
    files, invite codes, join proofs, previews and "not this one" marks), and the other
    codes and names (`EasyConnect.Code` and the automatic connection's Syncthing ids, tag and
    label; `GistFolder`'s profile folder names; `Ids`), and the time rules (`Repeat.matches`,
    `AlarmPlan`'s rings, `Trigger`'s conditions, distances and coordinates), and the numbers
    (`MathGen` from a seed through SplitMix64, `Stats`/`Score`/`Timing`, `Grouping`'s sorting
    and headings, and `RunDetector`, now a state value each reading advances), and a check-in's
    stored form (`Store.parseCheckin`/`checkinJson`: reading every form the apps have
    written, older ones included, and writing the canonical one). YAML stays a codec in
    each app (SnakeYAML, Yams) at the edge of backups: the core works on the JSON tree and
    keeps to Go's standard library. Before G2, the database adapter was proved on the
    emulator (`GoDatabaseTest`, `dbx.Trial`): the core reads and writes through
    `gistcore.Sql` (`GoSql` over `SqlBridge`) inside the app's transaction, on its thread,
    with typed values and query arguments (`SqlTx.queryTyped`) and savepoints. G2 started with
    comments (`Comments`): every call goes to the Go core as one request (`GoCoreCalls.run`,
    `gistcore.Run`, package `commands`), and a call that writes runs through
    `GoCore.pickWrite` (debug builds: Go writes in a savepoint that's undone, Kotlin writes,
    and the two cores' rows are compared). New comments from someone else no longer call the
    phone directly: the call writes a notification **effect** in its transaction
    (`pending_effect`, `Effects`), and `Effects.run` carries it out after the sync, at start
    and when Gist comes to the front (`PhoneEffects`), deleting what it did. Check-in results
    followed (`Results`, used by `Store`): reading, writing and forgetting slots and their
    answers go through the Go core (`results`) in their JSON form, while `Store` still
    decides what to write. Then check-ins themselves (`Checkins`, used by `Store`): the list,
    the waiting list and deletions are read and written through the Go core (`checkins`),
    each check-in in its canonical stored form. Then settings (`Settings`, under `DbPrefs`'s
    cache) and Store's whole save (`checkins.save`: backlog and change stamps, deletions, the
    order's time), so `Store` keeps only the caches. Profiles and device-wide values
    (`ProfileList`, `GistDb.state`, `deleteProfile`) followed, then backups as data
    (`Backup.exportTree`, `parseTree`, `plan`): what goes in a backup, checking one, and what
    each import choice does; the YAML, media and alarms stay in the app. For time, the
    app passes its own zone's offsets for the window a call needs (`TimeContext`), so the
    phone's zone database stays the authority; text for people (day names, "every day")
    stays in the apps. Random answers
    (new keys, sealed files, tokens) can't be compared, so debug builds check Kotlin's with
    Go instead (`GoCore.pickChecked`: Go opens Kotlin's sealed file, accepts its key pair).
    Secrets never reach Diagnostics: byte answers show as a hash, codes not at all. Until its last step the Go core reaches `gist.db`
    through the app's connection, so there's one writer. Everything that needs a device is covered by UI tests
  ([TESTING.md](TESTING.md)).

## How a ring flows

1. `AlarmScheduler` arms each check-in's next timed ring. `LocationTriggers` and
   `MovementWatch` watch places and runs.
2. When it's due, `AlarmReceiver` checks the trigger's conditions (days, where, already
   done or skipped).
3. What happens next depends on the commitment:
   - **Strict and soft:** the check-in joins the pending list, and `AlarmService` starts
     ringing (with a volume ramp, a volume guard, bring-back-to-front for strict, and a
     60-minute safety stop).
   - **Voice:** `VoiceService` speaks the line or plays the clip, and nothing waits.
4. `CheckinActivity` shows the ringing screen and runs the steps in order, pausing the
   sound while you work; `CheckingIn` (core) holds the steps, where you are and the
   answers, and logs them.
5. Answers are saved to `Store`. `Score` and `Stats` read them back for the start page
   and History.

## Files

The repository holds one folder per platform: `android/` (this app), `ios/` (the iPhone
app; `ios/GistCore` is its logic, ported file by file from the Kotlin below) and `shared/` (sample backups, sync test files and the database schema, which both
apps' tests check). The Android code
is in `android/app/src/main/java/dev/gist/checkin/`, and its plain-Kotlin logic in
`android/core/src/main/kotlin/dev/gist/checkin/` (marked **core** below).

**Screens**

| File | What it is |
|---|---|
| `MainActivity.kt` | the start page: setup card, check-in list, grouping, folding, scores |
| `CheckinEditActivity.kt` | a check-in's page: name, triggers, sound, background, commitment, steps, voice |
| `StepEditActivity.kt` | one step's page: math level, scan code, questions |
| `CheckinActivity.kt` | the alarm screen: ringing, pause, the steps in order; also for editing a past day and "Do it now" |
| `CheckinEdits.kt` (**core**) | the edit pages' rules: on and off, tasks, times and triggers (and changing their kind), sharing, notes, questions, deleting |
| `Ringing.kt` (**core**) | an alarm going off: closed, checking where you are, sounding, silent or spoken, and what's logged and waits; Snooze and Dismiss for soft ones; which check-ins arriving, leaving and runs ring |
| `CheckingIn.kt` (**core**) | one check-in being done: its steps, math, scans, questions, picking today's tasks, how long it took, and what's logged |
| `HistoryActivity.kt` | one check-in's last 30 days: stats, per-question counts, day grid |
| `LibraryActivity.kt` | "Add a check-in": the template library, or start blank |
| `ScanActivity.kt` | registers a code for a scan step |
| `NavDrawer.kt` | the ☰ menu on every page: profile rail, the start page's tabs, Connections, Backup, Settings, About |
| `SettingsActivity.kt` | Settings. This profile: a link to its page, appearance, pause length. This device: its name, Ring on this device, its Gist folder, automatic connections, stop syncing |
| `ProfileActivity.kt` | the profile page (the badge opens it): picture, name, your name for people, every profile |
| `CommentsActivity.kt` | a thread's comments: reading, writing, editing and deleting yours |
| `BackupActivity.kt` | backup export / import, CSV |
| `ProfilePicture.kt` | a profile's picture (256 px PNG in its files, a JPEG copy for syncing) and `AvatarView` (picture or first letter) |
| `AboutActivity.kt` | version, privacy, source code, Donate |
| `BaseActivity.kt` | shared theme handling (light / dark override) |

**Ringing and triggers**

| File | What it is |
|---|---|
| `AlarmPlan.kt` (**core**) | next occurrences: each time's next rings, following its repeat rule |
| `AlarmScheduler.kt` | arming the next occurrences with `setAlarmClock`; test rings; snooze |
| `Receivers.kt` | alarm fired → check conditions → ring or speak; reboot or clock change → re-arm |
| `AlarmService.kt` | sound, vibration, volume ramp and guard, pause, bring-back-to-front, safety stop |
| `SoftAlarm.kt` | Snooze and Dismiss for soft alarms (ringing screen and notification) |
| `VoiceService.kt` | voice check-ins: text-to-speech or a clip, through headphones, ducking other audio |
| `Notif.kt` | notification channels, the full-screen alarm notification, reminders, new comments |
| `Trigger.kt` (**core**) | trigger kinds (time, arrive, leave, run start / finish / partway) and their conditions; places |
| `LocationTriggers.kt` | place watching with proximity alerts, and "where am I?" checks |
| `RunDetector.kt` (**core**) | notices runs starting and finishing from step-counter readings |
| `MovementWatch.kt` | the step-watching service, and ringing on run start, finish and milestones |
| `Repeat.kt` (**core**) | day rules: every day, weekdays, chosen days, monthly dates |

**Steps**

| File | What it is |
|---|---|
| `Steps.kt` (**core**) | steps (any number, any kind, in order) and what each needs |
| `MathGen.kt` (**core**) | math problems at four levels |
| `ScannerView.kt` | camera preview with on-device QR and barcode decoding (Camera2 + ZXing) |

**Data**

| File | What it is |
|---|---|
| `Models.kt` (**core**) | the check-in model (`Checkin`, `AlarmTime`, `Question`, `SlotResult`…); `Ids`, `Assign` in `Ids.kt` |
| `Store.kt` | **core**: one profile's check-ins, results, pending rings and settings, and their JSON for backups and syncing; the default check-ins (`DEFAULT_CHECKINS`) |
| `GistDb.kt` | **core**: the database: schema, upgrades, caches, device state, deleting a profile's rows; `Prefs` and `DbPrefs`, settings as typed key-value rows |
| `Sql.kt` | **core**: the interfaces the platform provides: `Sql` (the database), `Row`, `Clock` |
| `Db.kt` | the database file on the phone (Android's SQLite): opens, creates and upgrades it, gives the core its `Sql`, and `Store(context)` |
| `Comments.kt` | **core**: comments on check-ins, tasks and notes: rows, and their items for your devices and for people |
| `CommentsUi.kt` | `Comments(context)`, what a thread is on (by name), and the 💬 button on cards |
| `StoreTables.kt` | **core**: check-ins, results, the waiting list and deletions as rows (read and write) |
| `SharedPrefs.kt` | a profile's settings (`Prefs`, in the core) as Android's `SharedPreferences`, for the code written against it |
| `LegacyImport.kt` | the one-time import from the preferences files of versions before the database |
| `Backup.kt`, `Yaml.kt` (**core**) | backup export and import: selective, with history, media and voice clips; YAML via SnakeYAML Engine; the `MediaFiles` and `Alarms` interfaces |
| `BackupFiles.kt` | `Backup(context)`, and the phone's `MediaFiles` (`BackgroundFiles`) and `Alarms` (`PhoneAlarms`) |
| `Backgrounds.kt` | stored background photos and video, and voice clips |
| `Background.kt` (**core**) | background type (none, photo, slideshow, video) and caption |
| `SafeUri.kt` | rejects picked files that point into the app's private storage |
| `ProfileList.kt` (**core**), `Profiles.kt` | profiles: names, order, the one you're on, adding, renaming, removing (as the iPhone's `Profiles`); in the app, which profile a Context, intent or alarm is for and where it keeps its files |
| `MediaFolder.kt` (**core**), `Backgrounds.kt` | a check-in's photos, video and voice clip: where they're kept and what's kept when the background changes; in the app, picking, shrinking and checking them |
| `ProfilePictures.kt` (**core**), `ProfilePicture.kt` | a profile's picture: when it changed (the later change wins), what one from elsewhere may be, the letter and color without one; in the app, decoding, cropping and drawing |
| `QuickTime.kt` (**core**), `QuickTimeApp.kt` | Ring in… and Ring again in…: one-off times, clearing passed ones |
| `Notes.kt` (**core**), `NotesApp.kt` | notes, and the note a check-in points to |
| `Days.kt` (**core**) | date helpers, including the before-4 AM rollover |

**Sync**

| File | What it is |
|---|---|
| `LinkCore.kt` (**core**) | the sync folder protocol: paths, keys and encryption (`LinkCrypto`), hellos, invites and their codes, numbered changes and snapshots (`LinkProtocol`); the `LinkFolder` interface |
| `FileFolder.kt` (**core**) | a sync folder by path |
| `Handshake.kt`, `ConnectPreview.kt` (**core**) | confirming before connecting: the preview sealed with the code's token, and "Not this one" |
| `Connections.kt` (**core**) | connections with people: inviting, joining, what's shared each way, adding to your list, done going back |
| `Host.kt` (**core**) | what connections and your devices ask of the phone |
| `ConnectionsApp.kt` | `Connections(context)`, `PhoneHost`, decoded pictures, syncing now or in the background |
| `LinkFolders.kt` | `LinkFolder.open(context, location)`: a path, or a folder picked in Files (`SafFolder`) |
| `Devices.kt`, `DeviceMedia.kt` (**core**) | your devices: everything kept in step through their folder, and photos, videos and clips between them |
| `DevicesApp.kt` | `Devices(context)`, syncing now or in the background |
| `GistFolder.kt` (**core**), `GistFolderApp.kt`, `GistRoot.kt` | each profile's folder in the Gist folder (its name, My devices, People); finding the Gist folder on the phone's storage |
| `EasyConnect.kt`, `Syncthing.kt` (**core**) | automatic connections: codes, showing and scanning them, letting in the device with the code, yes and "not this one", unsharing, against the `Syncthing` interface (as the iPhone's `EasyConnect`) |
| `EasyConnectApp.kt`, `SyncthingEngine.kt`, `SyncthingService.kt` | automatic connections on Android: with the profile's Gist folder, devices and connections; Syncthing inside Gist and keeping it running |

**Start page logic and text**

| File | What it is |
|---|---|
| `Score.kt` (**core**) | on-track scores and their red → green colors |
| `Stats.kt` (**core**) | logged and on-track counts, day marks |
| `Grouping.kt` (**core**) | ungrouped or grouped by category, group order, folding |
| `CheckinText.kt` (**core**) | short descriptions: times, triggers, steps, next ring |
| `Library.kt` (**core**) | the ready-made check-in templates |
| `Links.kt` (**core**) | the web pages the app opens (repository, donate, issues) |

**UI helpers**

| File | What it is |
|---|---|
| `Ui.kt` | small helpers for building layouts, buttons, cards and styled dialogs in code |
| `ReorderList.kt` | drag-to-reorder lists (steps, check-ins, groups) |

## The iPhone app

`ios/`: SwiftUI, for iOS 26 and newer (AlarmKit alarms), on iPhone and iPad. Its project is
`ios/project.yml` (XcodeGen; `ios/syncthing.yml` adds Syncthing). The rules are Android's:
the same database tables, backup and sync files, codes and connection steps, so the two
apps share everything, and the logic is ported file by file and tested against the same
shared files.

What iOS changes:

- **One model per profile, one list of alarms.** AlarmKit keeps one list of alarms per
  app, so `ProfileSession` holds an `AppModel` for each profile and sets every profile's
  alarms together (check-in ids differ between profiles). The pages show the current
  profile's model.
- **The menu** (`NavMenu.swift`) is an overlay above the start page's navigation stack;
  each of its pages replaces what's on that stack, so Back goes to the start page.
- **The Gist folder** is in the app's Documents (shown in Files as On My iPhone → Gist),
  kept as `docs:Gist/<Profile> - <code>` locations, since an iPhone app's container path
  changes between installs. A folder picked in Files can stand in for manual connections
  (a security-scoped bookmark).
- **Syncthing is a library**, as on Android: `Gistsync.xcframework`, made by CI with
  gomobile from Syncthing's source and Gist's bridge `shared/syncthing/gistsync`, called
  directly through `SyncthingAPI` (GistCore) and its `SyncthingBridge`, with the same calls
  as Android (`ios/SYNCTHING.md`, `shared/syncthing/README.md`).
- **Background:** iOS doesn't keep apps running, so automatic connections sync while Gist
  is open, for about 20 seconds after, and in background refreshes; places are watched by
  iOS (CLMonitor), and runs by keeping low-accuracy location on.

**Logic** (`ios/GistCore`, a Swift package, `swift test`):

| File | What it is |
|---|---|
| `Models.swift`, `GistData.swift` | Check-ins, triggers, steps, results and the rules for logging them |
| `CheckinEdits.swift` | The check-in page's rules: on and off, tasks, times (their days and where), places and runs, sharing, questions (as Android's core `CheckinEdits`) |
| `Ringing.swift` | Rings set off by a place or a run, voice check-ins coming due, what's logged and waits, and what opens full screen (as Android's core `Ringing`) |
| `CheckingIn.swift` | One check-in being done: its steps, math, scans, questions, picking today's tasks, how long it took, and what's logged (as Android's core `CheckingIn`) |
| `Logic.swift`, `Timing.swift`, `StartTabs.swift`, `Library.swift`, `QuickTime.swift` | Dates and the 4 AM rollover, scheduling, math, scores, stats, sorting, the start page's tabs, ready-made check-ins, Ring in |
| `AlarmPlan.swift`, `Places.swift`, `Runs.swift` | What to ring when, place crossings, run detection |
| `GistDB.swift`, `GistStore.swift`, `Profiles.swift` | `gist.db` on the system SQLite, a profile's rows, profiles |
| `Comments.swift` | Comments: rows, and their items for your devices and for people |
| `Backup.swift`, `YAMLCodec.swift`, `JSON.swift`, `JSONText.swift`, `ResultsCSV.swift` | Backups (YAML), JSON in the same key order as Android, the results spreadsheet |
| `LinkProtocol.swift`, `LinkCrypto.swift`, `LinkFolder.swift`, `Connections.swift`, `Devices.swift`, `DeviceMedia.swift`, `GistFolder.swift` | Sync folders, keys and invites, connections with people, your devices, media between them, the Gist folder |
| `ConnectFormats.swift`, `EasyConnect.swift`, `SyncthingAPI.swift` | Codes, previews and the "not this one" mark; automatic connections; Gist's calls to Syncthing's bridge |

**App** (`ios/Gist`):

| File | What it is |
|---|---|
| `GistApp.swift`, `AppModel.swift`, `ProfileSession.swift` | The app, one profile's state, every profile together |
| `StartView.swift`, `CheckinEditView.swift`, `HistoryView.swift`, `LibraryView.swift`, `FollowUpViews.swift`, `QuickTimeViews.swift` | The start page, a check-in's page, History, Add check-in, follow-ups, Ring in and Ring again |
| `RunView.swift` | A check-in running full screen (its steps) |
| `NavMenu.swift`, `ProfileViews.swift`, `SettingsView.swift`, `BackupViews.swift` | The menu, the profile badge and profile page (deleting it), the Settings (This profile, This device), About and Backup pages, the backup choices |
| `ConnectionsView.swift`, `Sync.swift`, `AutoConnections.swift`, `SyncthingEngine.swift`, `SyncthingView.swift` | Connections, where sync state and folders are, automatic connections running, Syncthing inside Gist, its debug page |
| `AlarmService.swift`, `QuietNotifier.swift`, `PlaceMonitor.swift`, `RunWatcher.swift`, `VoicePlayer.swift` | AlarmKit alarms and snoozes, No alarm reminders, places, runs, voice |
| `CommentsView.swift`, `CommentNotifier.swift` | A thread's comments and the card's 💬 button; new-comment notifications and opening them from a tap |
| `BackgroundViews.swift`, `MediaStore.swift`, `PlaceViews.swift`, `RunVoiceViews.swift`, `CodeScanner.swift`, `Theme.swift` | Backgrounds, media files, place and run editors, the camera scanner, colors and text |

## Tests and tooling

| Path | What it is |
|---|---|
| `android/core/src/test/` | the core's JVM unit tests ([TESTING.md](TESTING.md)) |
| `android/app/src/test/` | the app's JVM unit tests (code still in the app) |
| `android/app/src/androidTest/` | Espresso and UI Automator tests on an emulator |
| `android/app/src/debug/AndroidManifest.xml` | lets the screenshot script open screens directly (debug builds only) |
| `shared/core/` | the Go core (`gistcore`), its tests and the shared test files (`vectors/`) every core checks |
| `shared/backups/` | sample backups that both apps' tests import, so they stay compatible |
| `.github/workflows/` | Build: Android, Build: iOS, Release: Android, Release: iOS, Screenshots: Android, Screenshots: iOS, CodeQL: workflows, Security report, Cache: Android dependencies ([RELEASING.md](RELEASING.md), [SECURITY.md](SECURITY.md)) |
| `.github/actions/android-gradle/` | CI's Java and Gradle setup: the dependencies cache (restore only) and the Maven Central mirror |
| `.github/scripts/` | Gradle runner (retries when Maven is busy), UI test runner, screenshot script and demo data, test and dependency reports |

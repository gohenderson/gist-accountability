# Testing

This page covers the Android app first; the [iPhone app](#iphone-app) has its own suites
below. Android has two suites. GitHub Actions runs both on every
push to `main` and every pull request that touches `android/`, `shared/` or `.github/`
(other pull requests, like docs-only ones, skip them), and **Release** runs them first and won't publish if any fail
([RELEASING.md](RELEASING.md)). The test libraries are test-only; they're never
included in the APK you install.

## Running them locally

From Android Studio, or:

From the repository root:

```
gradle -p android :core:test testDebugUnitTest # unit tests, no device needed (seconds)
gradle -p android connectedDebugAndroidTest    # UI tests, with a phone or emulator connected (minutes)
```

To run one UI test class:

```
gradle -p android connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.gist.checkin.LockScreenTest
```

The UI tests change device state while they run: they lock and unlock the screen, set
and clear a PIN, and grant permissions. Run them on an emulator or a spare phone, not
the phone you rely on for alarms.

## Unit tests

On the plain JVM: `android/core/src/test` for the core (the app's logic, plain Kotlin, with
its database tests on a desktop SQLite, `JdbcSql`), and `android/app/src/test` for what's
still in the app (the database schema, diagnostics). They cover:

- **Profiles** (`ProfileListTest`): the first one always there, a new one empty and kept
  apart, switching only to one that's there, removing (not the first or the current one;
  nothing of it left), and the alarm screen going to a profile with an alarm waiting; the
  emulator's `ProfilesTest` has their files, alarms and pages.
- **Media and pictures** (`MediaTest`): photos, a video and a clip kept per check-in in order,
  only what the background shows kept, the picture's later change winning (one set before
  sharing by its file's time; the JPEG copy made again when older), a picture from
  elsewhere small enough, and the letter and color without one (as on the iPhone).
- **Ring in…** (`QuickTimeTest`): one-off times from now, to the minute and across midnight,
  passed ones cleared, and whether a ring was one.
- **The Gist folder** (`GistFolderTest`, `GistFolderCodeTest`): each profile's folder name
  and code (the iPhone's too), My devices, a folder per person under People (Jess, Jess 2),
  an invite waiting for its folder; the emulator's `GistFolderTest` finds the Gist folder on
  the phone's storage.
- **Backups** (`BackupTest`, with media and alarms in memory; the emulator's `BackupTest`
  does a round trip with real photo and video files and real alarms, and the dialogs):
  - every sample in `shared/backups/` imports with every setting intact (times with their
    own days, a place condition, all step kinds, place and run triggers, soft and voice
    check-ins, history with every status, tasks, notes and comments), and survives an
    export and re-import as version 4, 5 or 6; the iOS app's tests import the same files;
  - photos, video and a voice clip round-trip; a background whose media is missing is off;
  - choosing what to export; update, replace and copy (with or without history), and
    check-ins not chosen left alone; hand-edited YAML; bad files rejected with a message.
- **Comments** (`CommentsTest`): writing, editing and deleting yours; your devices (the
  later change wins); the shared `comments.json`; what goes to a connection and what's taken
  from one (each side changes only its own); backups keeping or renewing ids.
- **Connections** (`ConnectionsTest`, `InvitesTest`, `ConnectionsLinkedTest`, playing the
  other phone through the protocol in a plain folder; the emulator's tests of the same names
  have the pages):
  - both sides work out the same key and code; sealed files open only with the key, under
    the name they were written to; numbered changes, and a snapshot catching up; paths
    can't leave the folder;
  - invite, join, share both ways (only what's shared, nothing readable on disk), rename,
    stop sharing; removing a connection unshares;
  - invite codes however they're typed; a proof needs the token and the time; only the one
    with the invite is let in, once; an expired invite renewed; joining checks the invite
    is from that folder; connections made before invites;
  - adding what's shared to your list (your alarms set; their name and description follow
    theirs), who can do a task as they see it, and done going back both ways.
- **Confirming before connecting** (`HandshakeTest`): a preview opens only with its code; a
  "Not this one" withdraws the code on the side that showed it, from the page or any sync
  (your devices' too). `InvitesTest` also finds the folder an invite is for under People.
- **The Store's rules** (`StoreRulesTest`): follow-ups (copied without their times, right
  after the task), notes and their links, tasks (backups' version, the first tasks carried
  over, the backlog stamped), times with their own days, soft results out of the stats, and
  the run cheer in the library.
- **Your devices** (`DevicesTest`, `ConnectionsOnDevicesTest`, playing your tablet through
  the protocol, the phone's picture, media and alarms in memory; the emulator's `DevicesTest`
  has the pages, a real picture and Ring on this device):
  - joining: only the device with the invite is let in, once, and takes the key only from its
    inviter; it gets everything, and a device joining takes the others' order and settings;
  - the later edit wins, deletions go everywhere (with alarms and media), an answer made
    elsewhere stops waiting and ringing here, the later reorder and the later change of each
    setting win (Ring on this device never travels), the profile's picture both ways;
  - photos, videos and clips: sent once each, encrypted, waiting for their files, checked
    against their hash, the later change winning, cleaned up once read;
  - how far behind a device is and when it was last heard from; leaving, starting over
    (dot files kept), a group started over elsewhere; removing a device switches to a new
    key (two removed at once too), and a device that left isn't waited for; read changes
    and picked-up keys cleaned out;
  - connections on your devices: kept on one home device, shown on the others, removed
    everywhere, forgotten when their device leaves or is removed, taken over from the folder.
- **Sync files** (`SyncVectorsTest`, the shared `shared/sync/` files the iPhone app checks
  too): keys, sealing, invite codes and proofs, previews and "not this one", and reading a
  connection's folder and a My devices folder the iPhone would write, and automatic
  connections' codes.
- **Automatic connections** (`EasyConnectTest`, with Syncthing in memory, and
  `EasyConnectCodeTest`, as the iPhone's EasyConnect tests): showing a code (the folder and a
  setup folder shared with nobody, the code remembered, expiring), letting in only the device
  going by the code's tag (or one already known offering the setup folder), its yes (the
  folder shared) or no (the code withdrawn, a person's folder unshared, the device
  forgotten), withdrawing a code, scanning (the setup folder only, the preview, the answer,
  joining, giving up), unsharing (only devices sharing nothing else forgotten), the names and
  ids, and the codes themselves. The emulator's EasyConnect tests run two real Syncthings.
- **The database and Store** (`GistDbTest`, `StoreTest`):
  - a new database has every table and the first profile; versions 1 and 2 upgrade;
  - every check-in field round-trips, in the database and as JSON; results round-trip as
    backups and devices have them (unknown fields kept); the waiting list keeps its order;
  - with a test clock: tasks going into the backlog are stamped, and while syncing,
    changes, deletions, reordering and results carry when they happened;
  - shared settings travel between devices, and the later change wins; settings keep their
    types; each profile keeps its own; deleting a profile deletes its rows.
- **Next alarm:** with several times, the next alarm is the soonest one ahead and wraps to
  tomorrow's first. Daylight-saving changes are handled.
- **Math:** problems always have the right answer.
- **The edit pages' rules** (`CheckinEditsTest`): a task turned back on is back on the list;
  times kept in order without repeats (a changed one keeps its days); a new trigger an hour
  after the last (a task's once, today or tomorrow); a time becoming a place or run event
  (keeping its days and place) and back (at its window's start); sharing changing only the
  connections listed (unshared from the one who could do it, anyone can); a new note in the same category; questions added, changed, moved and
  removed; deleting taking it off what's waiting.
- **Places and runs** (`RingingEventsTest`, as the iPhone's `RingingTests`): arriving
  rings an arrival once a day (not leaving, not outside its window, again the next day), a
  skip isn't "rung" but waiting is, a run starting or finishing long enough, "N minutes into
  a run" once per run, and the day and time such a ring is for.
- **An alarm going off** (`RingingTest`): sounding and waiting (logged as rang), a deleted or
  closed one quiet, a test logging nothing, silent without a sound or when this device
  doesn't ring, a voice spoken and logged done (again for a place), checking where you are
  only when that time is due (skipped when you're not there), the time and day as armed or
  the nearest, Snooze and Dismiss for soft ones (a soft task done; a strict one only when
  asked), and answers from another device.
- **Doing a check-in** (`CheckingInTest`): its steps in order (or just Dismiss; a pick step
  left out with enough tasks on), math (a wrong answer gets a new problem), the registered
  code or hard math instead, questions (all yes/no answered, a number that's a number,
  typed ones cleaned), picking today's tasks, how long it took (not for soft, test or
  history ones), done logged without questions, a task done, early only when it isn't
  ringing, a test logging nothing, and fixing a past day from what was answered.
- **Dates:** the before-4 AM rollover, and "previous day" check-ins across months and
  years.
- **Repeat rules:**
  - weekdays skip the weekend;
  - monthly on the 1st or the last day, including February and leap years;
  - missing dates are skipped;
  - the next ring after Friday evening is Monday;
  - the descriptions read right.
- **Place triggers:** time windows across midnight, days, once a day, at / away, unknown
  location, distances, and parsing coordinates.
- **Running:** the detector's start and end (cadence, red lights, walk breaks),
  minimum-duration runs, and "partway into a run" milestones (timing, once a day vs every
  run, wording).
- **Text and descriptions:** stats, step descriptions, background descriptions, and what a
  voice check-in says.
- **Scores and grouping:** on-track scores and colors, categories and their order,
  folding and Expand all / Collapse all.
- **Sorting:** My order, Next alarm (no next ring last), Needs attention (no score last;
  ties keep your order), Name (ignoring case).
- **Commitment:** strict, soft and voice, and which ones count.
- **Library:** the templates are well formed, and copies get free names.
- **README:** keeps the `## Donate` heading the app's Donate button links to.

## UI tests

`android/app/src/androidTest`: Espresso and UI Automator on an Android 15 emulator. A second
job, **UI tests (Android 10, Go core)**, runs `GoCoreOnPhoneTest`, `GoDatabaseTest`, `GoCommentsTest` and
`AboutTest` on Android 10 (Gist's minSdk), where the system refuses calls newer Android allows;
native crash reports from either emulator are printed in the job log. By area:


- **End to end:** a real alarm fires while the screen is off, the alarm screen takes
  over, the alarm rings until the question is answered, and the answer is saved.
- **The alarm screen:**
  - **Getting out:** it can't be escaped with Back. Leaving a ringing alarm with Home
    brings it back to the front, both while ringing and after Start check-in.
  - **Steps:** Submit stays disabled until every question is answered; a wrong math
    answer gives a new problem; steps run in order; with no camera, the scan step offers
    the math fallback; a check-in with no steps only needs Dismiss.
  - **More than one:** two waiting check-ins run back to back.
- **Ringing:**
  - **Volume:** the first ring starts soft and ramps up to full volume; after a pause it
    resumes at full volume.
  - **Sound:** a real alarm plays the check-in's chosen sound; Silent plays nothing; a
    missing sound falls back to a default.
  - **Backgrounds:** a photo, a cycling slideshow and a playing (muted) video show behind
    the ringing screen, with the caption; caption-only works.
  - **Layout:** Start check-in sits in the bottom half.
- **Pausing:**
  - Start check-in silences a real ringing alarm and shows the countdown bar.
  - Each tap restarts the countdown; when it runs out the alarm rings again, and progress
    is kept.
  - The pause defaults to 45 s and can be changed in Settings.
- **Test rings:**
  - A test ring is marked as a test, logs nothing, and leaves the next real ring alone.
    End test stops it part-way.
  - A test rung from a check-in's page, with the phone locked and ended on the lock
    screen, leaves that page working after unlocking. Three variants: swipe lock, PIN lock
    with "display over other apps", video background.
- **Soft alarms:**
  - **Dismiss** stops it without the steps (logged as dismissed, soft). With no steps,
    Dismiss is the main button. The steps can still be done or abandoned.
  - **Snooze** rings the same time again later. The notification's Snooze / Dismiss work.
    Home doesn't pull it back.
  - **Strict alarms** have no Snooze, Dismiss or notification buttons.
  - **Stats:** soft results stay out of scores and averages, even after switching to
    strict.
  - **Settings:** commitment and snooze length are set on the check-in's page and kept in
    backups.
- **Voice check-ins:**
  - **Playing:** they speak instead of ringing (no alarm, nothing waiting, not counted).
    They stay quiet without headphones unless that's turned off. A recorded clip plays.
  - **Runs:** "partway into a run" fires at its time, once per run.
  - **Backups:** the clip goes into backups.
  - **Setup:** they're set up on the check-in's page (no steps or background; the run
    time is picked). The start page shows what one says, and no "Do it now".
- **Steps:**
  - **Order:** they're listed in their order; dragging Questions above Math reorders them,
    and the alarm runs the custom order.
  - **Repeats:** the same kind can run several times (math → questions → math); Math can
    be added again and again, and + Add step never disappears.
  - **Setting up:** a step that isn't set up says so and is skipped; adding Math opens its
    page and the difficulty saves; the scan spot name saves; up to 100 problems per step.
  - **Editing:** Duplicate copies a step; removing a step keeps the others' order.
  - **Old data:** check-ins saved before steps could repeat keep their steps.
- **Triggers:**
  - **Removing:** removing the last trigger leaves the check-in silent and says so.
  - **Adding:** + Add trigger, then turning it into "when I leave" with typed coordinates,
    keeps the time and adds the event.
  - **Places:** two places on one check-in are both watched, and either can ring.
  - **Old data:** a check-in saved with the old single trigger is converted.
  - **Per-time days:** they're saved and loaded. 4:00 AM "Tue" plus 4:45 AM "every day but
    Tue" set on the edit page arm the real alarm, and the next rings follow each time's
    days. Changing a time keeps its days.
- **Places:**
  - **Arriving:** arriving rings (once a day); leaving, or being outside the time window,
    doesn't.
  - **Conditions:** "only when at" skips when elsewhere and rings when there; "only when
    away" rings when elsewhere.
  - **Watching:** the place is watched while the check-in is on, and not when it's off.
  - **Setup:** choosing "arrive" and typing coordinates on the edit page saves the place
    and starts watching it.
- **Running:**
  - **Start and finish:** a run starting rings a start trigger; a finish rings only after
    a long enough run.
  - **The step watcher:** it runs only while needed (or says the phone has no step
    sensor).
  - **Setup:** choosing "finish running" and a minimum on the edit page saves them.
- **Several times a day:**
  - **Results:** each time's results are saved separately. History shows ✗ for a day if
    any time was off track or missed, and – for skipped days; fixing one time updates it.
  - **Removing times:** removing a time re-arms the alarm for the rest, and the last time
    can't be removed.
- **Do it now / Skip:**
  - **Skip** moves the alarm past that ring, and Undo restores it.
  - A skipped or early-resolved ring stays quiet when its time comes.
  - Early scanning has no fallback.
- **The start page:**
  - **Switch:** a card's switch turns its alarm off and on.
  - **Grouping:** grouped view shows a section per category, with "Other" last. The View
    menu holds By category and the four sorts; sorting keeps the grouping, and unticking
    By category ungroups.
  - **Dragging:** dragging a card moves it. Dragging a group moves it (your order first,
    then A–Z, "Other" last).
  - **Folding:** a group collapses and expands. Tapping a check-in's title folds it and
    back. Collapse all / Expand all folds groups and check-ins, also when ungrouped. The
    old Compact setting starts everything folded.
  - **Card styles:** folded and open cards share their background, corners and name size.
  - **Sorting:** Next alarm and Name reorder the list (switched-off check-ins last) and
    hide the drag handles, and your own order is kept. Needs attention sorts within each
    group. The choice is remembered.
  - **Scrolling:** folding while scrolled down never draws a frame at the top.
  - **Scores:** check-ins and groups show their score as color only (screen readers read
    the number); the overall score is at the top; a check-in's page shows its own; no
    history means no score.
- **A check-in's page:**
  - **Editing:** renaming saves as you type; questions can be added and reordered; a
    category can be set.
  - **On / off:** turning the alarm off and on cancels and reschedules the real alarm.
  - **Repeat rules:** Weekdays and Monthly-on-the-1st move the real alarm to the right
    day.
  - **Delete** works.
- **History:**
  - **Stats:** they're correct.
  - **Fixing a day:** fixing a day from the grid updates them.
- **Storage and backups:**
  - **Old data:** saving and loading work, including data from the first version.
  - **Round trip:** export, then import on a "fresh phone", restores check-ins, step
    order, answers, slideshow photos and video.
  - **Choosing:** only the chosen check-ins (and history) are exported.
  - **Existing check-ins:** importing one you already have can update it (history merged
    or kept), replace it (history too, or none) or add a copy ("Wake (imported)").
    Unchosen check-ins are left alone.
  - **Dialogs:** the export and import dialogs pass on what you tick.
  - **Hand-edited files:** hand-edited YAML imports; bad files are rejected without
    changing anything.
- **Library:**
  - **Opening:** + Add check-in opens it.
  - **Adding:** adding a template copies it (new id, schedule, questions), arms its alarm
    and opens it. A second copy gets "Water 2".
  - **Create your own** starts blank.
- **Settings and About:**
  - **Appearance:** Light and Dark override the phone's setting.
  - **About:** it opens from the start page and shows the version, Donate and the source
    link.
- **Gist's Syncthing** (`SyncthingTest`): it starts in Gist's process with its GUI and REST
  API off, keeps its device ID across restarts, won't start a second one, and stops.
- **Automatic connections** (two real Syncthings on the phone standing in for two phones:
  Gist's own, in the test's process, and Syncthing's program, `PeerSyncthing`, built by CI
  into the test APK only; skipped in builds without Syncthing):
  - **Connecting:** a scanned code connects and syncs My devices both ways; only the device
    going by the code's tag is let in.
  - **Yes and no:** yes shares the real folder; no withdraws the code on the other device and
    both forget each other.
  - **Two phones with two profiles each** (`EasyConnectProfilesTest`): Personal's My
    devices, Work's My devices, and people's connections both ways, one after another. After
    the first, the phones already know each other, so the scanning one is let in by offering
    the code's setup folder; a known device offering any other folder isn't.
  - **A person** (two profiles standing in for two people's phones): a scanned code makes
    their folder and connects once it arrives.
- **Connections kept on a device no longer yours** (the core's `ConnectionsOnDevicesTest`, GistCore
  `ConnectionsTests`): forgotten when that device leaves or is removed, or this one leaves.
- **Starting My devices over** (the core's `DevicesTest`, `ConnectionsWizardTest`): leftovers cleared
  when nobody else is in; other devices named, with Start over; dot files kept; a device
  whose group was started over elsewhere stops syncing and keeps its data.
- **Notes** (`NotesTest`, the core's `StoreRulesTest` and `GistDbTest`, the core's `BackupTest` with `notes.yaml`): the
  Notes tab last, + making a note whose page is details only, never ringing, the tabs each
  item belongs on, a task pointing to a note (picked on its page, See: on its card, gone
  when the note is), JSON and database round trips, and a version 1 database gaining the
  columns.
- **Comments** (the core's `CommentsTest`, `CommentsLinkedTest` through a connection, and `GistDbTest`, the shared `comments.json`; on the emulator, `CommentsTest` on the card): writing,
  editing and deleting yours from a card (and the card's count, new ones, and none new once
  opened); deleting a check-in taking its comments; your devices (the later change wins,
  someone else's being news); and with a connection played through the protocol: on what
  they share you send only yours, on yours everything goes to everyone it's shared with,
  they can't change yours or comment on what you don't share with them, edits and deletes
  spread; a version 2 database gaining the table; backups (the core's `BackupTest`: the
  `notes.yaml` sample's comments, a version 6 round trip, none without history, copies
  getting new ids and pointing to the note's copy).
- **Full-screen descriptions** (`EditAndHistoryTest`): editing full screen (Cancel drops,
  Done keeps, the box shows it), and Show all only on a card whose description is cut short.
- **Diagnostics** (`NavDrawerTest`, unit `DiagnosticsTest`): seven taps on About's header
  turn developer mode on, the page fills in, and turning it off takes it from the menu; CPU
  shares, sizes and durations.
- **Profile pictures** (`DevicesTest`, `ConnectionsTest`): to your devices (the later change
  wins, removing too, anything not an image ignored), to people and back, on their card,
  and too big ignored.
- **Pages** (`NavDrawerTest`, `ProfilesTest`, `ConnectionsTest`, `GroupingTest`): the badge opens
  the profile page (deleting a profile from it; not the first), Settings with This profile
  then This device, the setup link on Connections until both names
  are set, the tabs in the order Tasks, Backlog, Check-ins, and leaving Home folding
  everything and going back to Tasks.
- **How your devices are doing** (`DevicesTest`, the core's too): a device's card and details say how many
  changes it still has to read, then Up to date once its receipt says so, and when it was
  last heard from (its newest file's time).

## The Go core

Gist's Go core (`shared/core`, standard library only) has its own Go tests: the domain
packages (`days`, `links`) against the shared test files in `shared/core/vectors`, and the
`gistcore` facade for its conversions (JSON shapes, "" for none, errors, panics). The Kotlin core checks the same files
(`DaysVectorsTest`, `LinkVectorsTest`, `CodeVectorsTest`, `TimeVectorsTest`, which also
checks every zone case against java.time, `NumbersVectorsTest`, `ModelVectorsTest`; links also use `shared/sync/files/vectors.json`), and the emulator checks them against the Go core as gomobile built it
for Android (`GoCoreOnPhoneTest`, from the test APK's assets). They run first in Build:
Android's **Syncthing for Android** job. To run them yourself, with Go:

```sh
cd shared/core && go test -ldflags=-checklinkname=0 ./...
```

Debug builds run both cores side by side (`GoCore.Use.BOTH`): any difference is kept on the
phone, and `TestEnv.reset` fails the emulator test that caused one. `GoCoreTest` (JVM) covers
the choosing: Kotlin only, Go only (falling back to Kotlin when Go fails), and both;
byte answers compared by content and reported by a hash, secrets not reported, and random
answers checked rather than compared. On the emulator, keys, sealed files and previews made
by either core work in the other (`keysAndFilesCrossBetweenTheCores`), and for every zone
on the phone over the next two years the Go core, given the phone's offsets, agrees with
java.time on each clock change and the local times around it
(`everyZoneAgreesWithJavaTime`). `GoDatabaseTest` runs the database adapter's proof of
concept (`dbx.Trial`) on a database in memory, and `SqlBridgeTest` (JVM) checks the bridge's
values over the core tests' SQLite. `shared/core/vectors/time.json` is written by
`make_time.py` there (Python's zoneinfo and a model of the Kotlin rules), `numbers.json`
by `make_numbers.py`, and `models.json`'s inputs by `make_models.py` (its canonical forms by
`go test ./model -update` in `shared/core`, which the Kotlin core's `ModelVectorsTest` then
judges); run them again after changing a rule they cover.

Calls on the database (G2) have shared files too: `backup.json` (inputs by `make_backup.py`:
export from check-ins, results and comments; parsing good and damaged files; planning imports:
`commands/backup_test.go`, `BackupVectorsTest`, `GoBackupTest`, which also exports, reads and
imports a real backup in both cores), `profiles.json` (inputs by
`make_profiles.py`: every table's rows before; the profile and app_state rows after, and how
many rows each profile has in every table: `commands/profiles_test.go`, `ProfilesVectorsTest`,
`GoProfilesTest`, which also runs Gist's own profile calls in both cores), `checkins.json` (inputs by
`make_checkins.py`; each case's check-ins are written by the core under test, then every table
is compared: `commands/checkins_test.go`, `CheckinsVectorsTest`, `GoCheckinsTest`, which also
runs Gist's own check-in, waiting-list, deletion and settings calls in both cores; it also
covers settings and Store's save with its stamps), `results.json` (inputs by
`make_results.py`) for check-in results, checked the same three ways (`commands/results_test.go`,
`ResultsVectorsTest`, `GoResultsTest`, which also runs Gist's own result calls in both
cores), and `comments.json` (inputs by
`make_comments.py`; answers and rows after by `go test -ldflags=-checklinkname=0 ./commands
-update`) gives each case's comment and `pending_effect` rows, a request, its answer and the
rows after. Go checks it on a table in memory (`commands_test.go`), the Kotlin core on a
real SQLite (`CommentsVectorsTest`, the reference) and the emulator through the Go core on
Android's SQLite (`GoCommentsTest`, also run on Android 10), which also checks that Gist's
own comment calls write the same rows in both cores. `GoCoreWriteTest` (JVM) covers
`GoCore.pickWrite`: the same rows are no difference, different rows are reported and
Kotlin's kept, and a Go failure leaves nothing behind. `EffectsTest` covers `pending_effect`:
writing again replaces and raises seq, a rewrite while one is carried out stays, failures
are counted, and each profile has its own.

## Syncthing's bridge

Both apps run Syncthing as a library with Gist's bridge (`shared/syncthing/gistsync`). Its Go
tests (`gistsync_test.go`) run first in Build: Android's **Syncthing for Android** job, on
Linux, inside Syncthing's source at the release both apps build:

- it starts with its GUI and REST API off, and listens on nothing but its own sync port;
- usage and crash reports are off; it keeps its device ID across restarts, and refuses a
  second home while running;
- every call the apps make (names, devices, folders, options, paths, scans), with bad
  device IDs refused;
- two devices: a stock Syncthing program connects, shows up as pending under the name it
  gives, offers a folder, and files written on each side arrive on the other.

To run them yourself, with Go:

```sh
git clone --depth 1 --branch "$(cat android/syncthing.version)" https://github.com/syncthing/syncthing _syncthing-src
cp -R shared/syncthing/gistsync _syncthing-src/ && cd _syncthing-src
go build -tags noassets -o _peer ./cmd/syncthing && GISTSYNC_PEER=$PWD/_peer go test -tags noassets -v ./gistsync
```

## iPhone app

The **Build: iOS** workflow runs on macOS runners for every pull request that touches `ios/`,
`shared/`, its own workflow (`ios.yml`), the iOS Syncthing build script or
`android/syncthing.version` (the same way Build: Android checks what changed first; changes
to Android or other CI files don't run it):

- **Syncthing for iOS:** builds `Gistsync.xcframework` from Syncthing's source and the
  bridge (`shared/syncthing/gistsync`) with gomobile (cached by version, script and
  bridge), for the jobs below. The bridge's Go tests run in Build: Android's Syncthing job.
- **Build, unit tests (iOS):** generates the Xcode project, builds the app for the
  simulator with CodeQL watching, then runs GistCore's tests (`ios/GistCore/Tests`).
- **UI tests (simulator):** `ios/GistUITests`, the app driven like a person would,
  starting from the demo data each time: the start page, folding a check-in, adding one
  from the library or blank, answering questions, solving math (debug builds expose each
  problem's answer to the tests), a wrong answer, ending a test, adding an arrive trigger
  and a time that only rings at a place (by coordinates), a caption, the opening screen with
  a background, a run trigger, a voice check-in, and choosing what to export; profiles
  (the badge opening the profile page, a new empty profile from the menu's rail, switching
  back, deleting it from its page); Settings (This profile, then This device); the ☰ menu
  (its pages, what's highlighted, on pages
  over the start page); the tabs' order and Home folding everything when you leave it; the
  setup link on Connections until both names are set; comments on a card (write, edit,
  delete; the count and new ones); seven taps on About's title for
  Diagnostics, and turning it off; Ring in and Ring
  again; About and the results spreadsheet; connections, manual (a code for your device or
  a person, cancelling it, waiting for its folder, confirming with the other side's
  preview, Not this one, a device card saying how far behind it is) and automatic (Syncthing starts in the simulator and shows a QR
  code for your device and for a person); and Syncthing starting inside Gist and giving its device ID. On
  a failure, the **ios-ui-test-results** artifact has the `.xcresult` bundle (open it in
  Xcode for screenshots of each step) and the log.

The GistCore tests cover:

- **Shared backups:** every sample in `shared/backups/` parses, `every-feature.yaml`
  imports with every setting intact (the same checks as Android's `BackupTest`, in the core), and
  import → export → import loses nothing.
- **YAML:** the YAML 1.2 core schema (`20:09` and `2026-11-08` stay text), quoting text
  that would read back as something else, key order, comments, bad or duplicate-key files.
- **Backups:** the error messages, choosing what to export, media, and every import mode
  (new, update, replace, copy as "… (imported)", matching by id then name).
- **Logic** (ports of the Android unit tests): the 4 AM rollover, repeat rules, each time's
  own days, the next alarm, daylight saving, monthly dates, math answers, day marks,
  scores and colors, the logging rules, sorting and grouping.
- **The check-in page's rules** (`CheckinEditsTests`, as Android's core `CheckinEditsTest`):
  a task turned back on is back on the list, a new time an hour after the last (skipping
  taken ones), a time keeping its days and forgetting its place for "anywhere", up to ten
  places and ten runs, unsharing from the one who could do it letting anyone, and empty
  questions dropped.
- **Rings from places, runs and voice** (`RingingTests`, as Android's core `RingingTest`):
  logged and waiting once, a closed time quiet, No alarm silent, a voice said and logged
  done (again for a place), arriving and leaving once a day, a run starting, finishing
  (long enough) and partway in once per run, a timed voice said once, what still waits and
  what opens full screen (not soft, No alarm or when this device doesn't ring; always a
  test), and answers from another device.
- **Doing a check-in** (`CheckingInTests`, as Android's core `CheckingInTest`): its steps
  (a scan without a camera or code as hard math; a pick step left out with nothing to
  pick), math (a wrong answer gets a new problem), the registered code (a UPC either way)
  or hard math instead, questions (all yes/no answered, a number that's a number, typed
  ones cleaned), how long it took, early, a test logging nothing, only a soft one that
  rang logged as dismissed, and picking today's tasks.
- **Alarm plan:** a strict check-in's next ring plus its re-rings every 3 minutes; soft
  ones ring once; off and voice ones don't; done or skipped rings move to the next one;
  waiting strict check-ins keep re-ringing until done; test rings; which rings are
  waiting; snoozed soft alarms ring again (unless dismissed or already past).
- **Places:** the crossing log (where you were at any moment, repeats ignored, pruning),
  times at or away from a place (unknown rings anyway), the alarm plan leaving out and
  then adding a place-dependent time as you cross, due times skipped when the place
  didn't hold, arrive / leave with days, windows (across midnight) and once a day, and
  which places get watched.
- **Runs and voice:** the run detector (walking isn't running, a dash for the bus isn't a
  run, a traffic light doesn't end one, a run ends when the steps stop), start / finish /
  "N minutes into a run" with once-per-run milestones, and voice check-ins' times.
- **Library and scanning:** the templates (the same as Android's), adding a copy ("Water
  2"), and matching scanned codes (UPC-A as 12 or 13 digits).
- **Database and profiles:** the schema is `shared/db/schema.sql` (Android checks it too),
  everything round-trips through `gist.db`, a new profile starts empty, deleting one takes
  everything it kept, and profiles' letters, colors and folder codes match Android's.
- **Ring in and Ring again:** one-off times from now (to the minute, across midnight),
  clearing passed ones, and whether a ring was one.
- **Connections:** the sync files in `shared/sync/` (folders, keys, codes, previews, the
  "not this one" mark, written by an independent Python script), two people and two devices
  through one folder (and how far behind each device is, when it was last heard from, and
  the profile picture both ways, the later change winning, and starting My devices over), confirming manual codes (the sealed preview, a decline withdrawing the
  code before the next sync), Gist's calls to Syncthing's bridge (what's passed, and how its JSON answers are read), and
  automatic connections step by step against a Syncthing that answers from memory (only the
  tagged device let in, or a device already known that offers the code's setup folder, as
  when two phones connect for a second profile; yes shares the folder, no withdraws the code;
  the scanning side's reach, preview and answer; folder paths after the app's container
  moves).
- **Results spreadsheet:** the same columns and values as Android's CSV.
- **Comments:** yours (write, edit, delete, deleting the check-in), your devices (the later
  change wins), two people through one folder (one thread for both, each changing only their
  own, nothing taken on what isn't shared), the shared `comments.json`, a version 2
  database gaining the table, and backups (`SharedBackupTests`, as on Android).

Some things need a real device, so check them by hand:

- **Camera scanning:** register a code on a scan step, test-ring the check-in, scan a
  different code (it says so), then the right one.
- **Places:** add an arrive trigger for where you are, allow location Always, walk out of
  the circle and back in (or use Xcode's location simulation) with Gist closed.
- **Runs and voice:** add the library's "30 minutes in" and change it to 5 minutes, put
  headphones on, play music, lock the phone and jog for a few minutes.
- **Connections with an Android phone:** automatic and manual, your devices and a person,
  each way, once with Connect and once with Not this one (the other phone should cancel
  its code); then change a check-in on one and open Gist on the other.
- **Syncing in the background:** with automatic connections on, change something on the
  Android phone with Gist closed on the iPhone; it should arrive on the next background
  refresh (not on time), or at once when you open Gist.

## When Maven is busy

GitHub's runners share addresses, so Maven Central sometimes answers "429 Too Many
Requests". CI avoids most of it three ways:

- **A cache of downloads:** every Android job restores what Gradle downloaded from a cache
  that **Cache: Android dependencies** saves from `main` (after build-file changes, and
  daily). When a PR changes dependencies, the last saved copy is restored and only the new
  versions are downloaded.
- **A mirror:** CI (not local builds) asks Google's mirror of Maven Central first.
- **Retries:** `run-gradle.sh` retries Gradle twice, after 1 and then 2 minutes, when the
  log shows a 429, a 5xx or a dropped download. The run shows a "Repository busy"
  warning, and each failed attempt's log is kept in **build-logs**.

If a job still fails with a 429, rerun it.

## When a test fails

- **The run page** lists each failure with its message, and links to the exact line of
  test code.
- **The ui-test-logs artifact** has:
  - the HTML report;
  - a screenshot of the screen at the moment each UI test failed;
  - the emulator's full log.

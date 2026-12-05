# Gist's Go core

Gist's rules, written once in Go for Android and the iPhone. Both apps call it in their own
process through gomobile, built into the same library as Syncthing's bridge
([../syncthing](../syncthing/README.md)): `gistsync.aar` (Java class `gistcore.Gistcore`) and
`Gistsync.xcframework` (`GistcoreDayForAlarm`…). One Go runtime per app.

- `days/`, `links/`, `easyconnect/`, `gistfolder/`, `ids/`, `zone/`, `plan/`, `trigger/`, `mathgen/`, `stats/`, `grouping/`, `rundetect/`, `model/`, `dbx/`: the domain packages (`jsonx/` reads stored JSON as org.json's opt… calls do), Gist's rules in plain Go (no gomobile).
- `gistcore/`: the facade gomobile binds: it only converts types and recovers panics.
- `vectors/`: shared test files. The domain packages' tests, the Kotlin core's tests
  (`android/core`), the emulator tests (against the facade as built for Android) and the
  iPhone core's tests all check the same files.
- `CONTRACT.md`: how the apps and the core talk (calls, types, errors, effects, events,
  versions).

Run the tests with `go test -ldflags=-checklinkname=0 ./...` here (the flag is for
`androidpidfd`, which reaches into Go's `os`; the library is built with it too). CI runs them before building the library
(`.github/scripts/build-syncthing.sh`), which adds this module to Syncthing's as a local
replacement and binds `gist.dev/core/gistcore`.

## Calls

Simple values cross directly; lists and records cross as JSON text, as in `gistsync`.

| Call | What it does |
|---|---|
| `Version()` | The core's version; changes when a call is added or changes. |
| `DayForAlarm(date, hour, aboutYesterday)` | The day a check-in ringing at `hour` on `date` is about (before 4 AM is the day before). |
| `LastDays(n, today)` | The `n` days up to `today`, most recent first (JSON list). |
| `NewKeyPair()`, `CheckKeyPair(public, private)` | A P-256 key pair as JSON {public, private} (base64 X.509 / PKCS#8); whether two keys are a pair. |
| `SharedKey(myPrivate, theirPublic, linkID)` | A connection's key: ECDH, then HKDF-SHA256 with the connection id. |
| `Hkdf(secret, salt, info, length)` | HKDF-SHA256 (RFC 5869). |
| `PairCode(keyA, keyB)` | "4F7A-91C2": the code both phones show. |
| `Seal(key, label, plain)`, `Open(key, label, sealed)` | A sealed file: "GIST1", a nonce, AES-256-GCM with the label as additional data. |
| `Fingerprint(publicKey)`, `NewToken()`, `JoinProof(token, scope, side, publicKey, joinedAt)` | An invite's parts, and a joiner's proof it had the token. |
| `Base32(b)`, `Unbase32(text)` | Base32 without padding. |
| `InviteCode(kind, fingerprint, token)`, `ParseInvite(text)` | An invite's text code; reading a scanned or typed one (JSON, or "" when it isn't one). |
| `AnswerFile(deviceID)` | An automatic connection's answer file name. |
| `EncodePreview(preview)`, `DecodePreview(text)` | A connection preview (JSON {name, device, sample, count}) as it travels, and read back (JSON, or ""). |
| `SealPreview(token, encoded)`, `OpenPreview(token, sealed)`, `DeclineMark(token)` | A preview sealed with a code's token, opened, and the "not this one" mark. |
| `EasyCodeQR(code)`, `ParseEasyCode(text)` | An automatic connection code (JSON {kind, fingerprint, token, deviceId, folderId, name}) as QR text, and read back (JSON, or ""). |
| `DeviceID(raw)` | A Syncthing device ID in its usual form, or "". |
| `EasyTag(token)`, `SetupID(tag)`, `DevicesFolderID(groupID)`, `LinkFolderID(linkID)`, `DevicesLabel(profileName)` | An automatic connection's Syncthing names. |
| `FolderCode(id, length)`, `SafeName(name)`, `FolderName(id, profileName, taken)` | A profile's folder name in the Gist folder (taken: the other profiles' folder names, JSON list). |
| `NewID()` | A new id for a check-in, step or question (8 hex digits). |
| `ZoneOffset(zone, ms)`, `ZoneResolve(zone, date, hour, minute)` | A zone (the phone's offsets, CONTRACT.md "Time"): the offset at an instant, and the instant of a local time. |
| `RepeatMatches(repeat, date)` | Whether a repeat rule rings on a date. |
| `Occurrences(plan, now, zone, count)` | A check-in's next rings: JSON [{time (index), at, day}]; the plan is JSON {times, repeat, aboutYesterday}. |
| `NextTrigger(hour, minute, now, zone)` | The next instant it's that time locally. |
| `NearestTime(times, hour, minute)` | The index of the time closest to a time of day, or -1. |
| `TriggerInWindow`, `TriggerConditions`, `PlaceEventRings`, `RunEventRings`, `RunProgressRings` | Whether a trigger (as the apps store it) rings now. |
| `LocationAllows(where, place, distanceM, known)`, `DistanceM(…)`, `ParseCoordinates(text)` | Place conditions, distances, and coordinates as people paste them. |
| `MathProblem(level, seed)`, `RngNext(seed, count)` | A wake-up maths problem (JSON {text, answer}) from a seed, through Gist's generator (SplitMix64). |
| `DayMark`, `DayOnTrack`, `LoggedDays`, `Score`, `AverageScore`, `TimingDays`, `Median` | Stats and scores from results (JSON {day: {time: {status, answers, values, took}}}); -1 for none. |
| `GroupSort`, `GroupByCategory`, `GroupKey`, `GroupCategories`, `GroupMove`, `GroupReorderWithin`, `GroupAllFolded` | The start page's sorting, headings and dragging (check-ins as JSON [{id, name, category, next, score}]). |
| `RunStep(config, state, tick, t, total)`, `RunCadence(config, state, now)` | Run detection as a state value: a reading or tick gives the next state and maybe an event. |
| `NormalizeCheckin(checkin)` | A stored check-in (any form the apps have written) in its canonical form. |
| `Sql` (interface the app implements), `TrialSchema()`, `DatabaseTrial(sql)`, `DatabaseTrialFail(sql)` | The database through the app's connection (`dbx`), and the proof of concept before G2. |
| `BenchEcho(payload)`, `BenchQuery(sql, table)` | Diagnostics' speed test. |
| `Run(sql, request)` | A call on the database (`commands`): {"call", "args"} → its answer, JSON, in the app's transaction. Calls so far: `comments.all`, `.on`, `.get`, `.add`, `.edit`, `.delete`, `.restore`, `.takeDeviceItems`, `.linkItems`, `.takeLinkItems`; `results.query`, `.put`, `.delete`; `checkins.read`, `.write`, `pending.read`, `.write`, `deleted.read`, `.write`, `checkins.save`; `settings.load`, `.commit`; `profiles.all`, `.add`, `.rename`, `.delete`, `.current`, `.setCurrent`, `state.get`, `.set`; `backup.export`, `.parse`, `.plan` (CONTRACT.md, "Calls on the database"). |

## Moving a piece here

Android goes first; the iPhone takes each piece a step or two later. For each piece:

1. Shared test files in `vectors/`, checked by Go and by the Kotlin core's tests.
2. The Go version in a domain package, its facade call in `gistcore`, and a method on the Kotlin core's `GoCoreCalls` (`android/core`,
   `GoCore.kt`) that the app implements with `gistcore.Gistcore` (`GoCoreOnPhone`).
3. The Kotlin code calls `GoCore.pick(piece, …)` (`GoCore.pickWrite` for a call that
   writes the database: both cores write in turn, in a savepoint for Go, and their rows are
   compared). Release builds use Kotlin; debug builds
   run both and keep differences for Diagnostics, and a difference fails the emulator test
   that caused it.
   Random answers (keys, sealed files) use `GoCore.pickChecked`: debug builds check Kotlin's
   answer with Go instead of comparing.
4. After a release with no differences, release builds use Go for the piece; a release
   later, its Kotlin version is deleted.

Until the last step, the Go core uses the app's database connection (one writer on
`gist.db`); then Go opens `gist.db` itself.

## Steps

| Step | What moves |
|---|---|
| G0 | This package, the switch, Diagnostics' load and alarm timing; `Days` |
| G1 | Pure pieces: connections' keys, codes and previews (G1.1, `links`), other codes (G1.2, `codes`: Easy Connect, Gist folder, ids), time rules (G1.3, `time`, with the time zone rule in CONTRACT.md: Repeat, AlarmPlan, Trigger), numbers (G1.4, `numbers`: Score, Stats, Grouping, RunDetector, MathGen), formats (G1.5, `models`: a check-in's stored form; YAML and CheckinText stay in the apps) |
| G2 | First a proof of concept of the database adapter and a phone benchmark; then the database through the app (a Go `Sql` the apps implement), commands with pending effects: Comments (G2.1, `comments`, with `pending_effect` and its notifications), check-in results (G2.2, `results`), check-ins, the waiting list and deletions (G2.3, `checkins`), settings and Store's save (G2.4, `settings`, `checkins.save`), profiles and device-wide values (G2.5, `profiles`; Library, Steps, QuickTime and Notes don't touch the database and move with the screens in G4), backups as data (G2.6, `backup`), then Library, Steps, ProfileList, QuickTime, Notes, Backup |
| G3 | Connections (with the connection folder's files: hellos, changes, snapshots, receipts), Devices, the Gist folder and media; Easy Connect calls `gistsync` directly |
| G4 | CheckingIn (a state value the app keeps, no Go object), Ringing, CheckinEdits; the ring decision only if it fits the alarm budget |
| G5 | Go opens `gist.db`; the Kotlin core goes |

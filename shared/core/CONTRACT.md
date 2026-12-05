# Gist's Go core: the contract

How the apps and the core talk. Android and the iPhone call it in-process through gomobile;
anything else (a desktop app, tools, tests) would call the domain packages directly or through
a facade of its own. Parts marked **G2+**, **G3+** or **G4** start with that step of the plan
(`README.md`); until then they're the agreed design, not code.

## Layers

- **Domain packages** (`days/`, `links/`, …): Gist's rules in plain Go, with idiomatic types
  and no gomobile shaping (no "" for none, no JSON text, no flags for missing values). They
  build and test anywhere Go does, and never check which operating system they're on.
- **Text for people** (day names, "every day", "when you arrive at Gym") stays in the apps,
  in their language and format; the core deals in values.
- **File formats on top of JSON** (YAML backups) are codecs in the apps (SnakeYAML on
  Android, Yams on the iPhone): the core reads and writes the JSON tree, and keeps to Go's
  standard library. A desktop app would add its own YAML codec at its edge too.
- **Stored JSON is read field by field** as org.json's `opt…` calls read it (`jsonx`): a field
  of the wrong type takes its default instead of spoiling the rest. Where Android's org.json
  and the JVM's differ (a JSON `null` read as text), the core follows the JVM's: the default.
- **The facade** (`gistcore/`): the only package gomobile binds. It converts gomobile's types
  to the domain's and back, recovers panics, and does nothing else: no rules live here.
- **The shared test files** (`vectors/`): the behavioural contract. The domain packages, the
  Kotlin core and the iPhone core all check them; the emulator checks the facade as built for
  Android.

## Calls

- **Queries** (G1): pure functions of their arguments, one exported function each.
- **Commands** (G2+): one call per user action (`SubmitCheckin`, not a call per field), and
  one database transaction each. The core never calls the app to cause a side effect: it
  records **effects** (below) for the app to carry out.

### Calls on the database (G2+)

Every call that reads or writes `gist.db` goes through one facade call, `Run(sql, request)`:
the request is JSON {"call": "comments.add", "args": {...}} and the answer is JSON (a record,
a list, `true`/`false`, a number or `null`). One entry point keeps gomobile's and each app's
glue the same size as calls are added; package `commands` is the list (`commands.Calls`).

- **Args** always carry `profile`. Anything random or from the clock comes from the app: new
  ids (`id`, `newIds`) and `now`, so both cores write the same rows.
- **Sync items** cross as a list of [key, text] pairs, in the order the app read them (a map
  would lose it); items the core writes for sync come back as values (JSON objects) that the
  app writes out, so the files keep the app's formatting.
- **What stays in the app:** settings (when you last read a thread), backup formats, text for
  people, and carrying out effects.
- **Comments** (G2.1): `all`, `on(thread)`, `get(id)`, `add(thread, text, id, name, now)`,
  `edit(id, text, now)`, `delete(id, now)`, `restore(thread, list, keepIds, newIds, now)`,
  `takeDeviceItems(items, gone, now)`, `linkItems(linkId, shared, myName)`,
  `takeLinkItems(linkId, items, shared, now)`. A comment is {id, thread, text, name, mine, via,
  at, updatedAt, deleted, gotAt}; the takes answer {news, changed} and ask for a notification
  per thread with news. `vectors/comments.json` checks them.
- **Results** (G2.2, tables `slot_result` and `answer`): `query(checkinId, day, time)` (each
  optional, "" for any) answers check-in → day → time → slot; `put(slots, replace)` writes
  [{checkinId, day, time, slot}], each replacing what was there (`replace`: forget that
  check-in's other results first); `delete(checkinId, day, time)` (a check-in is required). A
  slot is the form backups and your devices use: {"s", "a", "early", "w", "soft", "v",
  "rangAt", "took"}, values in `v` as numbers when they're plain numbers, and keys a newer app
  wrote kept as they are. What to write (soft, merged answers, when it changed, completing a
  task) stays in `Store` until settings move. `vectors/results.json` checks them.
- **Check-ins** (G2.3, tables `checkin`, `checkin_trigger`, `step`, `question`,
  `checkin_share`, `pending`, `deleted_item`): `checkins.read` answers the profile's
  check-ins in order, each in its canonical stored form (package `model`; `backlogAt` kept for
  one that isn't a task); `checkins.write(checkins, gone)` replaces them in the given order and
  deletes the comments of `gone`; `pending.read`/`pending.write(pending)` the waiting list
  [{checkinId, day, time, practice}] (each once, in order); `deleted.read` ({id: when}) and
  `deleted.write(deleted)` ([[id, when]]). Writing reads each check-in as `model.Parse` does,
  so a value the stored form would correct is corrected in the database too.
  `checkins.save(checkins, now)` is Store's whole save (G2.4): a task that has just gone into
  the backlog gets `backlogAt` now (unless it brought its own); with tracking on (setting
  `gist`/`trackChanges`), one changed here gets `updatedAt` now, deleted ones are remembered
  in `deleted_item`, and a new order sets `gist`/`orderAt`; the first save sets
  `gist`/`checkinsSaved`. It answers the check-ins as saved. `vectors/checkins.json` checks
  them.
- **Settings** (G2.4, table `setting`): `settings.load(ns)` answers {key: {type, value}} for
  types `i`, `l`, `b`, `f` (its text), `s` and `set` (a list), leaving out values it can't
  read; `settings.commit(ns, clear, puts)` applies [{key, type, value}] in order ({key} alone
  removes it), clearing the namespace first with `clear`. A value not of its type's kind is
  refused. The app keeps the cache (`DbPrefs`).
- **Profiles and device-wide values** (G2.5, tables `profile` and `app_state`; no `profile`
  argument): `profiles.all` (in order, the first profile there even before it has a row),
  `profiles.add(profileId, name)` (last; name trimmed, "Profile" if blank),
  `profiles.rename(profileId, name)` (blank: unchanged; the first profile gets its row),
  `profiles.delete(profileId)` (with everything the profile keeps), `profiles.current`,
  `profiles.setCurrent(profileId)` (only one that's there), `state.get(key)` and
  `state.set(key, value)` (null removes). Whether a profile may be removed, and setting up a
  new one's empty list, stay in `ProfileList` (Store's save). `vectors/profiles.json` checks
  them.
- **Backups** (G2.6): `backup.export(choices, myName, exportedAt)` answers a backup's data
  without its media ({format, version, exportedAt, checkins, entries, comments?}: version 6 with
  notes or comments, 5 with tasks, "once" or pick-tasks, else 4); `backup.parse(root)` checks a
  file's data (the YAML as JSON) and answers {checkins, entries, comments}, or {problem, detail}
  with problem `notBackup`, `newer`, `older`, `duplicates` or `damaged`;
  `backup.plan(local, file, imports, newIds)` answers what each import choice does, in order:
  [{fileId, mode, id, name}]. What stays in the apps: the YAML, photos, videos and clips (files
  on the phone, base64 in the file), messages for people, and the import's writes and alarms,
  which go through the calls above. `vectors/backup.json` checks them.

The core meets the app at three kinds of boundary, and only these:

| Boundary | Direction | What |
|---|---|---|
| **Database adapter** (G2 to G5) | Core reads and writes through the app | `gist.db` through the app's connection: queries, batches, transactions (below). Goes away in G5, when the core opens `gist.db` itself |
| **Platform capabilities** | Core reads only | A connection's folder, media files, the device's name: host interfaces the app implements |
| **Effects** | App acts | Alarms, notifications, syncs, the place and step watchers (below) |

## Types across gomobile

- `string`, `bool`, `int` (Java `long`), `int64`, `[]byte`, and `error` as the last result
  (an exception in Kotlin, `NSError` in Swift).
- Records and lists: JSON text. Shapes are documented on each call; missing values are JSON
  `null`. The core reads JSON numbers with `UseNumber`, so 64-bit integers survive.
- "Not one" (not an invite, not a preview) is `""`, not an error. Errors are for bad input and
  failures.
- An empty `[]byte` arrives as null in Kotlin; the app's adapter turns it back into empty.

## Errors

An error's text starts with its category: `invalid:` (bad input), `notfound:`, `conflict:`
(G2+), `internal:` (a bug, including a recovered panic). Go types never cross. Compare mode
compares categories.

## Effects (G2+)

Every effect Gist has is **idempotent per key**: "make the platform match the database for
this thing". Setting a check-in's alarm again replaces it; showing a notification again
replaces it; asking for a sync again is harmless. So effects are reconciled, not delivered
exactly once:

- **The table:** `pending_effect(profile_id, kind, key, seq, payload, created_at, failures)`,
  primary key `(profile_id, kind, key)` (each profile's effects are its own, and go with it). Kinds: `alarm` (key: check-in id), `notification` (its id), `sync`
  (connection id), `location` and `movement` (the place and step watchers). Writing the same
  kind and key again replaces the row and raises `seq`, so effects coalesce. The payload is
  versioned (`{"v":1,…}`) and may be empty when the app reads the state itself (an alarm).
- **Atomic:** a command writes its state change and its `pending_effect` rows in the same
  transaction.
- **The app:** after a command, and at process start and on resume, it reads the pending rows,
  carries each out, and deletes it with `WHERE kind=? AND key=? AND seq<=?` (so a newer write
  of the same effect isn't lost).
- **The app dies between doing and deleting:** the next drain does it again, which is
  harmless because every kind is idempotent.
- **Failure:** an effect that fails (or that the app's version doesn't know) stays pending
  with its `failures` counted, shown in Diagnostics ("Effects waiting"). Nothing is dropped.
- **Kinds in use:** `notification` for new comments (G2.1): key `comments:<thread>`, payload
  {"v":1, "thread", "ids"}; writing it again adds ids to those still waiting.
- **Safety net:** the app's full reconcile (`AlarmScheduler.scheduleAll`: after every ring, on
  boot, after an update, when the time or zone changes) stays.
- An effect that couldn't be repeated safely gets its own rule when one appears; none does
  today.

## Long-running state (G4)

An open check-in is a **state value**, not a session. The core's calls take the state (JSON,
with a version and the check-in's id) and an action, and return the next state, what to show,
and any effects: `Answer(state, input)`, `Submit(state)` (which writes the database). The app
keeps the value where it keeps a page's state today (Android's saved instance state, iOS's
state restoration), so it survives the process ending. No Go object is ever handed to the app,
and nothing is written until submit. The core checks the state against the database on
submit; a state with a version it doesn't know starts the check-in again.

The run detector already works this way (G1.4): each step-counter reading takes its state value
and gives the next one and maybe "a run started" or "finished"; the app keeps the state.

## Randomness

Anything random that must come out the same in every core comes from a seed through Gist's
generator: SplitMix64 (version 1), 64-bit seed taken as its bits, `Between(lo, hi)` = lo + the
next 64 bits (unsigned) modulo the range's size. `shared/core/vectors/numbers.json` checks the
sequence. Keys, tokens and ids use each platform's secure random, and aren't compared.

## Events (G3+, only if needed)

There's no event stream: nothing needs one. Pages query the latest state (one coarse query
per page), and anything that must last (a person's change arrived, a code was declined) is
already state in the database. If a consumer appears, events follow these rules:

- One global sequence (`INTEGER PRIMARY KEY` in the database); payloads carry a version.
- Each consumer keeps its own cursor in its own place, so no consumer can make another miss
  events. `Events(since)` returns the events after `since` and the next cursor; reading one
  twice is safe.
- Kept: the last 1,000 events or 30 days, whichever is more. A cursor older than the oldest
  kept event gets `reset: true`: re-query the state instead.
- Progress (a sync's percentage) is never an event: it's a query.

## Time (G1.3+)

- Calls that need the clock take the **UTC instant** and the **IANA zone id**
  (`America/New_York`), never only an offset. Days roll over at 4 AM local time (a core
  constant, not a setting).
- **A local time that doesn't exist** (in a spring-forward gap) means the same wall time
  shifted forward by the gap: a 2:30 alarm on that night rings at 3:30. **A local time that
  happens twice** (fall-back) means its first occurrence. The core works this out from the
  zone's offsets itself; it never relies on Go's `time.Date`, which doesn't promise a choice.
  This is java.time's behaviour, which Gist's alarms have used so far.
- Each platform's zone database is the authority there, so **the app passes its zone's
  offsets** for the window a call needs: JSON {"zone", "offset", "transitions": [{"at",
  "offset"}]} (Android: `TimeContext`). Go's own zone data isn't used: on Android it reads an
  older system copy than the one Android 10+ updates, and on the iPhone it has none. The
  emulator checks, for every zone over the next two years, that the Go core given these
  offsets agrees with java.time.
- A zone change while running reconciles every alarm (Android: `TIMEZONE_CHANGED`).

## The database adapter (G2 to G5)

- **One writer:** the app's connection (`SQLiteDatabase` on Android) until G5. Its own locking
  serializes commands; the core keeps no shared mutable state outside the database.
- **Thread rule:** Android binds a transaction to the thread that began it. The core calls the
  adapter only on the goroutine the app called in on (cgo runs those callbacks on the caller's
  thread), and never starts a goroutine that touches the database.
- **Coarse:** a query returns all its rows as one JSON list; a batch runs many statements in
  one call; transactions and savepoints are explicit calls. No call per row.
- **SQL for the oldest SQLite:** Android 10 ships SQLite 3.22, so the core's SQL leaves out
  what came later: upsert (`ON CONFLICT … DO UPDATE`, 3.24; coalesce with an `UPDATE` and an
  `INSERT OR IGNORE`), window functions (3.25), `RENAME COLUMN` (3.25), `NULLS FIRST/LAST` and
  `IIF` (3.30), generated columns (3.31), `RETURNING` and `DROP COLUMN` (3.35), `->>` (3.38)
  and `STRICT` tables (3.37). The Android 10 emulator job runs the core's database tests.
- **Values:** SQLite's null, integer (64-bit), real, text and blob. Blobs cross as base64 in
  JSON; null and empty text stay different.
- **Errors:** an error from the adapter rolls the command's transaction back and returns
  `internal:` (or `conflict:` for a constraint).
- **Proof of concept** (done before G2: `dbx.Trial`, run by the emulator's `GoDatabaseTest`
  on a database in memory): a batch over two tables and `pending_effect` (coalescing, `seq`
  rising); null, empty text, a blob, 2^53+1, the largest long, reals (2.0 stays a real) and
  emoji written and read back; typed query arguments (Android's own query binds them as text,
  so the bridge binds them itself: `SqlTx.queryTyped`); a savepoint rolled back after a
  constraint error (reported as `conflict:`) and one kept; rows-changed counts; every call on
  the caller's thread; and a command that fails leaving nothing behind. The core goes through
  `gistcore.Sql` (`GoSql` over `SqlBridge` in the app).

## Lifecycle, threads and process death

- No setup for queries. From G2, `Init(config)` is lazy, idempotent and cheap: Android starts
  Gist's process for an alarm, so starting must do no work. There's no shutdown (mobile gives
  none reliably); `Close()` is for tests.
- **Killed at any moment:** every command is one transaction and the core keeps no state in
  memory that matters, so a process ending loses nothing. Pending effects and the reconcile
  cover what was mid-way.
- One core per process. Queries are pure and safe from any thread; commands (G2+) may be
  called from any thread, serialized by the database.
- **Goroutines:** the core starts none, so nothing runs in it while the app is suspended. Any
  it starts later go through one helper that recovers panics into an error log (shown in
  Diagnostics), and each one's stop condition is written here. Every exported call recovers
  panics. Syncthing's goroutines are outside the core.
- **No crash isolation:** the core runs in the app's process. A fatal Go error (Syncthing's
  included) ends the app.

## Performance budgets

p95 on the slowest phone we test (a Galaxy S9+, Android 10), measured in Diagnostics' debug
benchmark before G2 and again with database work:

| Kind of call | Budget |
|---|---|
| On the main thread | 4 ms per crossing, 16 ms per user action |
| Interactive, off the main thread | 100 ms (open a page's data, submit a check-in) |
| Alarm path, cold start | At most 50 ms more than the Kotlin path before the ring decision |
| Background (backup, sync bookkeeping) | No latency budget; allocations and battery watched |

Diagnostics' **Run speed test** (developer mode, any build: `GoBench`) measures an empty call;
for 1, 50 and 300 records a whole call against these budgets and each part apart (Kotlin
writing the JSON, the call into Go and back, Go's own share, Kotlin reading the answer); and
reading 50 and 300 rows through the adapter. Up to 200 runs each, stopping after 1.5 seconds
once there are 20, so about 30 seconds at most; the row shows its progress. Budgets are judged
on release builds: a debug build runs Kotlin several times slower.
JSON stays unless a budget is missed and serialization is the
cause.

## Versions

- **Contract:** `Version()` changes whenever a call is added or changes. The app and its core
  ship in one build, so this is for Diagnostics and checks, not negotiation.
- **Build:** the app's version and build number (with every difference in Diagnostics).
- **Database schema:** the app's schema version (G2+).
- **Payloads:** effect and event payloads, and an open check-in's state, carry a version.
- **Sync files between phones:** the formats in `shared/sync` (`gist-link` version 1, …). Two
  phones can run different releases, so these are the versions that matter most: a change
  must read the old format or bump the version.

## Compare mode (debug builds)

The Kotlin core answers; the Go core runs too and any difference is kept on the phone
(`GoCore.pick`). Random answers are checked, not compared (`GoCore.pickChecked`). Byte answers
show as a hash; keys, tokens and codes never show. G2+: database writes are compared by running
Go inside a savepoint, reading the rows it touched, and rolling it back; then Kotlin writes and
the rows are read again (`GoCore.pickWrite`). Effects are compared as data (the `pending_effect`
rows each core wrote; payloads as JSON), and only Kotlin's are kept and carried out. With Go
alone, Go writes in a savepoint that's undone if it fails, and Kotlin writes instead.

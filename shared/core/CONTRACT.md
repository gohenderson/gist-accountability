# Gist's Go core: the contract

How the apps and the core talk. Android and the iPhone call it in-process through gomobile;
anything else (a desktop app, tools, tests) would call the domain packages directly or through
a facade of its own. Parts marked **G2+** start with that step of the plan
(`README.md`).

## Layers

- **Domain packages** (`days/`, `links/`, …): Gist's rules in plain Go, with idiomatic types
  and no gomobile shaping (no "" for none, no JSON text, no flags for missing values). They
  build and test anywhere Go does, and never check which operating system they're on.
- **The facade** (`gistcore/`): the only package gomobile binds. It converts gomobile's types
  to the domain's and back, recovers panics, and does nothing else: no rules live here.
- **The shared test files** (`vectors/`): the behavioural contract. The domain packages, the
  Kotlin core and the iPhone core all check them; the emulator checks the facade as built for
  Android.

## Calls

- **Queries** (G1): pure functions of their arguments, one exported function each.
- **Commands** (G2+): one call per user action (`SubmitCheckin`, not a call per field). The
  response carries the result and the **effects** the app must carry out, as data: schedule or
  cancel an alarm, show or clear a notification, sync a connection. The core never calls the
  app to cause a side effect.
- **Reads from the app** (G2+): what the core can't own yet goes through host interfaces the
  app implements: the database (until G5), a connection's folder, media files. These are
  coarse: a query returns all its rows as JSON, a batch runs many statements, transactions
  are explicit.
- **Long-running state** (G2+) has an id, not an object: `StartCheckin` returns an id, later
  calls pass it. The core keeps such state in the database, so it survives Android ending the
  process. No Go object is ever handed to the app.

## Types across gomobile

- `string`, `bool`, `int` (Java `long`), `int64`, `[]byte`, and `error` as the last result
  (an exception in Kotlin, `NSError` in Swift).
- Records and lists: JSON text. Shapes are documented on each call; missing values are JSON
  `null`.
- "Not one" (not an invite, not a preview) is `""`, not an error. Errors are for bad input and
  failures.
- An empty `[]byte` arrives as null in Kotlin; the app's adapter turns it back into empty.

## Errors

An error's text starts with its category: `invalid:` (bad input), `notfound:`, `conflict:`
(G2+), `internal:` (a bug, including a recovered panic). Compare mode compares categories.

## Events (G2+)

Polled, never pushed: `Events(since)` returns the events after cursor `since` and the next
cursor. Events that must survive the process ending (a person's change arrived, a code was
declined) are kept in the database; others (progress) live in memory and can be lost. The app
polls when it comes to the foreground and while a page that shows them is open.

## Lifecycle and threads

- No setup for queries. From G2, `Init(config)` is lazy, idempotent and cheap: Android starts
  Gist's process for an alarm, so starting must do no work. `Close()` is for tests.
- One core per process. Every call is safe from any thread; the core serializes database
  writes.
- The core starts no goroutines today. Any it starts later go through one helper that
  recovers panics into an error log (shown in Diagnostics), and each one's stop condition is
  written here. Syncthing's goroutines are outside the core.

## Versions

- **Contract:** `Version()` changes whenever a call is added or changes. The app and its core
  ship in one build, so this is for Diagnostics and checks, not negotiation.
- **Build:** the app's version and build number (with every difference in Diagnostics).
- **Database schema:** the app's schema version (G2+).
- **Sync files between phones:** the formats in `shared/sync` (`gist-link` version 1, …). Two
  phones can run different releases, so these are the versions that matter most: a change
  must read the old format or bump the version.

## Compare mode (debug builds)

The Kotlin core answers; the Go core runs too and any difference is kept on the phone
(`GoCore.pick`). Random answers are checked, not compared (`GoCore.pickChecked`). Byte answers
show as a hash; keys, tokens and codes never show. G2+: database writes are compared by running
Go inside a savepoint and rolling it back; effects are compared as data and neither core's are
carried out twice.

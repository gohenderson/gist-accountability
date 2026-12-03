# Security

## Reporting a vulnerability

Please **don't open a public issue** for a security problem. Use GitHub's private
reporting instead: the repository's **Security** tab → **Report a vulnerability**. Include
what you found, how to reproduce it, and which version you tested (it's on the app's
About page).

I'll acknowledge the report as soon as I can, fix confirmed problems in a new release,
and credit you if you'd like.

Only the latest release is supported.

## What Gist has access to

Gist is designed to have as little to protect as possible:

- **Nothing online except Easy Connect.** There are no accounts, servers, analytics, ads
  or crash reporting. Gist's own code never opens a network connection. The internet
  permission is for **Easy Connect** only: Syncthing, run inside Gist only while you have
  Easy Connect on, syncs the folders you connect with the devices you connect, over TLS,
  using Syncthing's discovery and relay servers to find them. Gist declines Syncthing's
  usage reports and turns off its crash reports. Syncthing runs inside Gist's own process
  and Gist calls it directly: its web GUI and REST API are off, so nothing listens on the
  phone for Gist to talk to (no local port or key another app could try), and no plain
  HTTP is allowed anywhere.
- **Data stays in the app's private storage:** check-ins, answers, and background and voice
  media. It leaves the phone only when you export it, as a backup file or CSV, to a
  place you choose.
- **Your location** (place triggers) and **step counts** (running triggers) are read on the
  phone, used only to decide whether to ring, and never sent anywhere. The only locations
  stored are the places you save.
- **Files you pick** (photos, videos, audio clips, backups) go through a check that
  rejects the app's own private files, and are copied in with size limits.
- **Every component is private** (not exported), except the start page and the boot
  receiver, which only re-arms alarms after a restart or a clock change.
- **Two dependencies**, both small, open-source and pure Java: ZXing core and SnakeYAML
  Engine. Backups are parsed as plain data only.
- **Syncthing** (Easy Connect) is built by CI from Syncthing's own source, at the release
  tag in `android/syncthing.version`, with Gist's small bridge
  (`shared/syncthing/gistsync`, shared with the iPhone app), as a library in Gist's
  process. The bridge's tests check it starts with no GUI or API and listens on nothing
  but its own sync port. A rare fatal error in Syncthing ends Gist's process too (alarms
  already set still ring; one ringing at that moment stops).
- **Gist's Go core** (`shared/core/gistcore`), where Gist's rules are moving, is built into
  the same library, from the repository, with Go's standard library only: no network code
  and no other dependencies. Each call returns a panic as an error instead of ending the app.
  Connections' encryption is there too (Go's `crypto` packages: P-256 ECDH, HKDF-SHA256,
  AES-256-GCM, HMAC-SHA256), the same formats as the Kotlin core's, checked against the
  same test files. Release builds still use the Kotlin core's; debug builds run both and
  keep differences on the phone without keys, tokens or codes.
- **All files access.** Gist and Syncthing reach the Gist folder
  (`/storage/emulated/0/Gist`) by path, so other apps can share it too, which Android
  only allows with All files access (Android 10: the storage permission). Gist asks for it
  on the Connections page, only when you sync, and reads and writes only inside the Gist
  folder (paths from connections are checked so they can't leave their folder). On
  GrapheneOS, Storage Scopes can limit Gist to the Gist folder.
- **The iPhone's Gist folder** is in Gist's own Documents, which Files shows as On My
  iPhone → Gist (so a sync app can be pointed at a folder in it). Only that folder is
  shown: the database, media and settings stay in Gist's private storage. A folder picked
  in Files instead is reached through a security-scoped bookmark, and paths from
  connections are checked the same way.
- **Syncthing on the iPhone** (automatic connections) is linked into Gist as a library,
  built by CI from Syncthing's source at the same release as Android's, and runs only while
  automatic connections are on and Gist is open (or in the short background time iOS gives
  it). It shares a folder only with a device that proved it scanned that code, as on
  Android. iOS asks before Gist may reach devices on your local network (Syncthing finding
  your phones on the same Wi-Fi); without it, connections go over the internet. Background
  refreshes (iOS's, now and then) only run the same sync. As on Android, Gist calls it
  directly through the same bridge, with its GUI and REST API off (so there's no local
  port, key or plain-HTTP exception), and usage reports, crash reports and upgrade checks
  are off.
- **Profile pictures** go to your other devices and to the people you're connected with,
  inside the same encrypted changes as everything else synced (a small JPEG). A picture
  from someone else is only shown if it's a small image (at most 256 KB and 1024 pixels a
  side); anything else is ignored.
- **Comments** go only where the thing they're on goes: to your devices, and to the people
  it's shared with, inside the same encrypted changes. A person's comment is only taken if
  it's on something shared with them or something of theirs, and only they can change or
  delete it (each comment is tied to the connection it came through); yours can't be changed
  from outside. Comments are plain text, shown as text (never as links or markup), and
  capped at 4,000 characters.
- **Before connecting** (manual codes), the side showing the code puts a short preview in
  the connection's folder (names only), encrypted with a key derived from the code, so only
  whoever has the code can read it; "Not this one" leaves a mark only the code could make,
  and the side showing the code withdraws it before its next sync.

## Automated checks

- **Dependabot** (`.github/dependabot.yml`) opens a pull request each week when a library
  (Android's or the iPhone app's Swift packages) or GitHub Action has an update or a
  security fix. Each PR runs the full test suite.
- **CodeQL** scans for security issues before a pull request is merged and weekly on
  `main`: the Kotlin code in **Build: Android** and the Swift code in **Build: iOS** (it
  watches each app's own build, so nothing is built twice), and the workflows in
  **CodeQL: workflows** (`.github/workflows/codeql.yml`, every pull request). Results are
  under **Security → Code scanning**.
- **Security report** (`.github/workflows/security-report.yml`) runs on Mondays and
  checks:
  - outdated build tools, libraries and Actions, including Actions on old Node.js
    versions;
  - known vulnerabilities in every resolved dependency, using the free OSV database;
  - the iPhone app's Swift packages and Syncthing (both apps' version) against their
    latest releases;
  - known vulnerabilities in Syncthing's Go code and the Go standard library it's built
    with, using Go's own scanner (govulncheck), which lists only those in code Syncthing
    calls;
  - open CodeQL alerts (Kotlin, Swift and the workflows).

  Vulnerable libraries that only the build tools use (never the APK) are raised to a fixed
  version in `android/build.gradle.kts` until the Android Gradle plugin ships one itself.

  If it finds anything, it opens (or updates) an issue labeled `security-report`,
  assigned to the repo owner, and GitHub emails you. It closes the issue when everything
  is clear. Run it any time from **Actions → Security report → Run workflow**.
- **Workflows:** all third-party Actions are pinned to commit SHAs, and workflows get
  read-only permissions unless a job needs more.
- **Downloads in CI:** CI fetches Maven Central libraries from Google's mirror of it
  (`maven-central.storage-download.googleapis.com`) before Maven Central itself, release
  builds included, because Maven Central turns away busy shared runners. Android's own
  libraries still come from Google's Maven. Gradle checks each file's checksum either
  way, and the app itself is unchanged: Gist still opens no network connections.
  Downloads are cached by **Cache: Android dependencies**, which only runs on `main`;
  pull requests can read that cache but never write it.
- **Releases:**
  - signed with a key kept only in a protected `release` environment;
  - every release run waits for the owner's approval;
  - every APK ships with a SHA-256 checksum.

  See [RELEASING.md](RELEASING.md).

## For the repository owner

- Keep GitHub's notification emails on (Settings → Notifications → Email).
- Turn on **Dependabot alerts** and **Private vulnerability reporting** under the repo's
  **Settings → Code security**. Only you can change those settings.

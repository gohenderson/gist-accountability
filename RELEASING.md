# Builds and releases

Everything is built by GitHub Actions. Releases are signed with a key that never
touches the repository, and every release waits for the owner's approval.

## Workflows

| Workflow | Runs | Does |
|---|---|---|
| **Build: Android** (`build.yml`) | every pull request (not pushes to `main`), each release, weekly (without the UI tests), on demand | debug APK, unit tests, lint, CodeQL on the Kotlin code (watching the debug build), and UI tests on an emulator. The debug APK and all logs and reports are attached to the run. A first job checks what changed: if nothing in `android/`, `shared/` or `.github/` did, the build and tests are skipped (shown as skipped, which still satisfies required checks). |
| **Release: Android** (`release.yml`) | a new `android-v*` tag (a release you publish on GitHub, or a tag you push), or on demand to rebuild one | the whole Build: Android workflow first; if it passes, and once you approve, a signed APK published as a GitHub release with a `.sha256` checksum |
| **Screenshots: Android** (`screenshots.yml`) | after each Android release, or on demand | the app on an emulator with demo data, captured page by page |
| **Build: iOS** (`ios.yml`) | every pull request (not pushes to `main`), each iOS release, weekly (without the UI tests), on demand | the app built for the simulator with CodeQL on the Swift code (watching that build), GistCore's unit tests, and the app's UI tests on a simulator; see [TESTING.md](TESTING.md). Like Build: Android, a first job checks what changed: if nothing the iPhone app is built from did (`ios/`, `shared/`, `ios.yml` itself, the iOS Syncthing build script, `android/syncthing.version`), the build and tests are skipped. Android's workflows and other CI files don't trigger it. |
| **Release: iOS** (`release-ios.yml`) | a new `ios-v*` tag (a release you publish on GitHub, or a tag you push), or on demand to rebuild one | the whole Build: iOS workflow first, like Release: Android (on the tag when the tag starts it; for a rebuild, on the branch or tag picked under **Use workflow from**, so pick the tag); if it passes, and once you approve, the unsigned `Gist.ipa` built from the tag with its version and published as a GitHub release with a `.sha256` checksum |
| **Screenshots: iOS** (`screenshots-ios.yml`) | after each iOS release, or on demand | the app on an iPhone and an iPad simulator with demo data, captured page by page |
| **CodeQL: workflows** (`codeql.yml`) | every pull request, weekly, on demand | security scanning of the workflow files (the apps' code is scanned in their builds); see [SECURITY.md](SECURITY.md) |
| **Security report** (`security-report.yml`) | Mondays, or on demand | outdated and vulnerable dependencies; see [SECURITY.md](SECURITY.md) |
| **Cache: Android dependencies** (`gradle-cache.yml`) | pushes to `main` that change Android's build files, daily, on demand | builds everything once and saves what Gradle downloaded, so the Android jobs restore it instead of asking Maven for it (see [TESTING.md](TESTING.md)). It's the only workflow that saves that cache; on a daily run with nothing new it only restores it, so it isn't evicted. |
| **Combine Dependabot PRs** (`combine-dependabot.yml`) | on demand | merges the open Dependabot PRs you list (or all of them) into one PR, so they need one round of checks and one merge. Takes only PRs Dependabot opened whose commits are all its own; skips any that conflict or are already in `main`, and lists them in the PR. Needs a `COMBINE_TOKEN` secret, see below. |

All third-party Actions are pinned to commit SHAs. Dependabot keeps those pins up to date.

### Combining Dependabot PRs

Several Dependabot PRs at once? Run **Actions → Combine Dependabot PRs → Run workflow**,
with the PR numbers (say `59 60 61`) or nothing for all of them. It opens one PR with them
all and comments on each one it took; merge that, and Dependabot closes the others on its
next check.

It needs a `COMBINE_TOKEN` secret, once: create a **fine-grained personal access token**
(GitHub → Settings → Developer settings) for this repository only, with **Contents**,
**Pull requests** and **Workflows** set to read and write, and add it under the repo's
**Settings → Secrets and variables → Actions**. The workflow's built-in token can't push
changes to workflow files (which Actions updates make), and checks don't run on PRs it
opens.

## Making a release

Release tags carry the platform: `android-v1.2.3` for the Android app and `ios-v1.2.3` for
the iPhone app, since the two won't always ship together. Releases are titled "Gist for
Android 1.2.3" and "Gist for iOS 1.2.3". Releases made before the prefix keep their plain `v…`
tags, and those still work for rebuilding them.

A release starts with its tag, which you make. GitHub won't let a workflow's own token tag a
commit whose history changed a workflow file, so the release workflows never make tags.

- **From GitHub (works on a phone):** **Releases → Draft a new release → Choose a tag**, type
  the new tag (`android-v1.0.0`), choose **Create new tag on publish** with `main` as the
  target, then **Publish release** (its title and description are replaced, so anything will
  do).
- **Or push a tag:** `git tag android-v1.0.0 && git push origin android-v1.0.0`.
- **To rebuild an existing release:** **Actions → Release: Android → Run workflow** with its
  tag, and pick the same tag under **Use workflow from**, so the tests run on it too. Run with a tag that doesn't exist, it stops at once and says how to make it.

The new tag starts **Release: Android**. It builds and tests everything, then **pauses for
approval** (Actions → the run → **Review deployments**) before it can read the signing key.
After approval it:

1. signs the APK;
2. attaches the APK and its `.sha256` to your release (or publishes a release, for a tag you
   pushed), titled "Gist for Android 1.0.0", with a short description of the download and
   GitHub's list of what changed since the previous Android release. A release you published
   shows without its files until then (about 40 minutes), and its own title and description
   are replaced. A rebuild does the same;
3. starts the Screenshots: Android workflow.

To install a release, open its `.apk` on your phone, and allow "Install unknown apps"
for your browser or file manager when Android asks.

### The iPhone app

- Make the tag the same way, `ios-v1.0.0`: publish a release with it on GitHub, or push it.
  **Run workflow** rebuilds an existing one (pick the tag under **Use workflow from** too).
- **Release: iOS** builds and tests the tag's commit (the whole Build: iOS workflow), then
  **pauses for approval** (the same `release` environment). After approval it builds
  `Gist.ipa` from the tag, with the tag's number as the app's version (`1.0.0`; a suffix
  like `-beta` stays in the tag only) and the run number as its build, attaches
  `gist-ios-v1.0.0.ipa` and its `.sha256` to the release, with the title and description
  set the same way ("Gist for iOS 1.0.0", changes since the previous iOS release), and
  starts the Screenshots: iOS workflow.
- The ipa is **unsigned**: sideload it with your own Apple ID ([BUILDING.md](BUILDING.md)).
  There are no secrets to set up. If the `release` environment only allows some tags (see
  below), add `ios-v*`.

## One-time setup: a signing key

Android only installs an update if it's signed with the same key as the installed app,
so releases need one permanent key. You create it once on your computer and store it as
secrets in a protected `release` environment. It never needs to be in the repository.

1. **Create the key.** `keytool` comes with Android Studio, in its `jbr/bin` folder.
   ```
   keytool -genkeypair -v -keystore gist-release.jks -alias gist \
     -keyalg RSA -keysize 4096 -validity 10000
   ```
   It asks for a password and some name fields. The name fields can be anything.
2. **Base64-encode it:**
   - macOS / Linux: `base64 < gist-release.jks | tr -d '\n' > gist-release.b64`
   - Windows (PowerShell): `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\gist-release.jks")) | Set-Content -NoNewline -Encoding ascii gist-release.b64`
3. **Create the environment.** On GitHub, open **Settings → Environments → New
   environment** and name it `release`.
   - Under **Deployment protection rules**, tick **Required reviewers**, add yourself, and
     **Save protection rules**. Every release run then waits for your approval before it
     can read the signing key.
   - Optionally, under **Deployment branches and tags**, choose **Selected branches and
     tags** and add tag rules `android-v*` and `ios-v*` (and `v*`, to rebuild older
     releases).
   - Under **Environment secrets → Add environment secret**, add:

   | Secret | Value |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | contents of `gist-release.b64` |
   | `ANDROID_KEYSTORE_PASSWORD` | the password you chose |
   | `ANDROID_KEY_ALIAS` | `gist` |
   | `ANDROID_KEY_PASSWORD` | the same password, unless you set a separate key password |

   Add them **only** as environment secrets, not as repository secrets. Any workflow can
   read repository secrets without approval.
4. **Back up `gist-release.jks` and the password** somewhere safe, such as a password
   manager. If you lose them, future releases can't update the installed app. You'd have
   to uninstall it, which deletes your data, so export a backup first.

If a secret is missing, the release run stops with an error naming it.

## Screenshots

- **What it captures:** an Android emulator on GitHub opens the app with demo data, then
  captures:
  - the start page (plain, grouped and dark);
  - history;
  - a check-in's page and a step's page;
  - the library;
  - settings and About;
  - the alarm screen (math and questions).
- **Where they go:** the PNGs are attached to the release and shown in its notes, and
  published to the `screenshots` branch, which the README's images point to.
- **If it fails:** the release is still published.
- **Without releasing:** use **Actions → Screenshots: Android → Run workflow** and leave
  the tag empty.
- **iPhone app:** **Screenshots: iOS** does the same on an iPhone simulator (the start page
  light and dark, a check-in's page, a test ring, History, Settings, the library, an opening
  screen) and an iPad one, published to the `ios-screenshots` branch.

To make this possible, *debug* builds let these screens be opened directly from the
command line (`android/app/src/debug/AndroidManifest.xml`). The release APK you install doesn't.

## When something fails

- **Compile errors** appear as annotations on the run page and on the exact lines of
  code.
- **The job summary** shows Gradle's "What went wrong" section and the end of the log.
- **The build-logs / release-logs artifact** has the full Gradle logs plus the lint and
  build reports.
- **Failing tests:** see [TESTING.md](TESTING.md#when-a-test-fails).

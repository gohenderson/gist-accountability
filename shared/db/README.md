# Gist's database

`schema.sql` is Gist's database (gist.db), the same on both phones: Android's `Db.SCHEMA`
(`android/app/src/main/java/dev/gist/checkin/Db.kt`) and the iPhone's `GistDB.schema`
(`ios/GistCore/Sources/GistCore/GistDB.swift`). Both apps' tests check their schema against
this file (`SchemaTest.kt`, `GistDBTests.swift`), so a table changed on one has to change on
the other, and here.

## Versions

The database's version is SQLite's `user_version`. A new install makes the latest schema
at once; an older one is brought up to date step by step:

- **1:** the first.
- **2:** notes. `checkin.is_note` (1 for a note: a check-in that never rings, on the Notes
  tab; its `kind` stays `checkin`) and `checkin.note_id` (the note a check-in or task points
  to). Both are added with `ALTER TABLE … ADD COLUMN`, so nothing has to be copied.
- **3:** comments. A new `comment` table (and its `comment_thread` index), made as it is in
  a new install.
- **4:** effects. A new `pending_effect` table: what a command asked the app to do
  (show a notification, set an alarm, …) that it hasn't done yet (`shared/core/CONTRACT.md`).


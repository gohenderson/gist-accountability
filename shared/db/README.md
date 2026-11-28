# Gist's database

`schema.sql` is Gist's database (gist.db), the same on both phones: Android's `Db.SCHEMA`
(`android/app/src/main/java/dev/gist/checkin/Db.kt`) and the iPhone's `GistDB.schema`
(`ios/GistCore/Sources/GistCore/GistDB.swift`). Both apps' tests check their schema against
this file (`SchemaTest.kt`, `GistDBTests.swift`), so a table changed on one has to change on
the other, and here.

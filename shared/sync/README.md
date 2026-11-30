# Sync test files

Both apps' tests read these, so an iPhone and an Android phone are known to write and read
the same sync files:

- `files/vectors.json`: fixed keys, the shared key they agree on, the pair code, a sealed file,
  an invite code and a join proof.
- `files/folder/`: a connection folder as either app writes it (side A shared two items, then
  changed one and removed the other; side B joined with an invite and read change 1).
- `files/devices/`: a My devices folder (device A set it up and showed an invite; device B
  joined with it; A let B in with the group key, sealed for B, and published), with A's
  preview in it, encrypted with the invite's code.
- In `vectors.json`, for making a connection: `easy` (automatic codes, the tag, setup and
  folder ids, an answer file's name) and `preview` (a preview as the side showing a code sends
  it, sealed with the code, and the "not this one" mark).

- `files/comments.json` (written by hand): comments as a connection sends them ("~c:" items, on
  the sender's things and on the receiver's), what the receiver ends up with, and comments from
  your other devices ("k:" items). Checked by both apps' comments tests.

`files/` is what the tests read (the Android tests get it as assets). Checked by `android/app/src/androidTest/.../SyncVectorsTest.kt` and
`ios/GistCore/Tests/GistCoreTests/SyncVectorsTests.swift`.

`make_vectors.py` makes them (fixed keys and nonces, so its output doesn't change):
`python3 shared/sync/make_vectors.py` (needs the `cryptography` package).

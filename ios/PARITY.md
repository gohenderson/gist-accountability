# iPhone ↔ Android parity

What the Android app has and where the iPhone app stands: everything, as of phase 7.
Where iOS does something its own way, the row says so. The plan, in phases: Phase 0 shared formats; 1 SQLite; 2 profiles; 3 navigation and
small features; 4 Gist folder and the new Connections page; 5 Syncthing spike; 6 automatic
connections; 7 docs.

Legend: ✅ done · 🟡 partly · ⬜ not yet

## Check-ins and tasks
| Feature | iOS | Phase |
|---|---|---|
| Check-ins, tasks, backlog, picking today's tasks, follow-ups | ✅ | |
| Alarms (AlarmKit), strict and soft, snooze, no alarm | ✅ | |
| Steps: questions, math, scan a code, commitment | ✅ | |
| Places, run triggers, voice check-ins | ✅ | |
| Backgrounds, captions, voice clips | ✅ | |
| History and scores | ✅ | |
| Backups (same YAML as Android) | ✅ | |
| Results spreadsheet (CSV, the same columns as Android) | ✅ | 7 |
| **Ring in…** (one-off time a while from now) | ✅ | 3 |
| **Ring again in…** after a one-off ring | ✅ | 3 |
| On a specific date starts on today (asks the time if it's passed) | ✅ | 3 |
| Notes (the Notes tab; a check-in or task pointing to one) | ✅ | |
| Comments on everything (yours editable; to your devices and people; notifications) | ✅ | |

## Storage and profiles
| Feature | iOS | Phase |
|---|---|---|
| SQLite store (`gist.db`, same tables as Android: `shared/db/schema.sql`) | ✅ | 1 |
| Profiles: new, rename, delete, switch; every profile's alarms ring | ✅ | 2 |
| Profile badge at the top right of every page (picture or first letter), opening the profile page | ✅ | 2 |
| Profile pictures, to your devices and to people (shown on their card) | ✅ | 2 |

## Navigation
| Feature | iOS | Phase |
|---|---|---|
| ☰ menu on every page (not the alarm screen or scanner), profile rail | ✅ | 3 |
| Backup on its own page; Settings: appearance, profiles (the pause after a tap is Android only: iOS stops its own alarm) | ✅ | 3 |

## Connections
| Feature | iOS | Phase |
|---|---|---|
| Manual connections and your devices (folder format, keys, invites) | ✅ (shared/sync) | |
| Connection codes and previews (formats: `ConnectFormats.swift`) | ✅ | 0, 4, 6 |
| Gist folder per profile (`Gist/<Profile> - <code>/My devices`, `People/<name>`) | ✅ (in Gist's Documents; a folder from another app can stand in) | 4 |
| Connections page: setup link, + New connection, one list of cards; Settings with This profile and This device | ✅ | 4 |
| New connection, step by step (who, create or connect, how) | ✅ | 4 |
| Confirm before connecting; Not this one withdraws the code (manual) | ✅ | 4 |
| Every sync withdraws a turned-down code first | ✅ | 4 |
| Syncthing built in (gomobile, Sushitrain as the reference) | ✅ (`ios/SYNCTHING.md`) | 5 |
| Automatic connections: setup link, confirm, withdraw, status | ✅ (sync while open, plus background refresh) | 6 |

## Docs
| Feature | iOS | Phase |
|---|---|---|
| USER_GUIDE iPhone section, SECURITY, ARCHITECTURE, TESTING, README, About | ✅ | 7 |

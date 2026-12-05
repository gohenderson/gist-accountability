#!/usr/bin/env python3
"""Writes the inputs of profiles.json: the calls on profiles and device-wide values (package
profiles through commands in Go; ProfileList and GistDb.state in the Kotlin core). Each case
gives every table's rows before; after it, the profile and app_state tables are compared row
by row and every other table by how many rows each profile has. Answers and what's after are
filled in by the Go core's golden test (cd shared/core && go test -ldflags=-checklinkname=0
./commands -update); the Kotlin core (ProfilesVectorsTest, real SQLite) is the reference.
"""
import json


def keep(profile, n):
    """One row in every table a profile keeps, for profile, numbered n."""
    c = f"c{n}"
    return {
        "checkin": [{"profile_id": profile, "id": c, "position": 0, "kind": "checkin", "name": "Morning", "enabled": 1,
                     "about_yesterday": 0, "commitment": "strict", "alert": "sound", "snooze_minutes": 10,
                     "voice_source": "text", "voice_headphones_only": 1, "repeat_kind": "daily", "background_kind": "none",
                     "background_interval_sec": 10}],
        "checkin_trigger": [{"profile_id": profile, "checkin_id": c, "position": 0, "kind": "time", "hour": 7, "minute": 0,
                             "where_mode": "anywhere", "once_per_day": 1, "min_run_minutes": 0}],
        "step": [{"profile_id": profile, "checkin_id": c, "position": 0, "id": "s", "kind": "questions", "math_count": 3,
                  "math_level": 2, "pick_count": 3}],
        "question": [{"profile_id": profile, "checkin_id": c, "step_position": 0, "position": 0, "id": "q", "text": "Q?",
                      "type": "yesNo", "yes_is_good": 1}],
        "checkin_share": [{"profile_id": profile, "checkin_id": c, "connection_id": "L1"}],
        "slot_result": [{"profile_id": profile, "checkin_id": c, "day": "2026-12-01", "time": "07:00", "status": "done"}],
        "answer": [{"profile_id": profile, "checkin_id": c, "day": "2026-12-01", "time": "07:00", "question_id": "q", "yes_no": 1}],
        "pending": [{"profile_id": profile, "seq": 0, "checkin_id": c, "day": "2026-12-01", "time": "07:00", "practice": 0}],
        "deleted_item": [{"profile_id": profile, "item_id": "x", "deleted_at": 5}],
        "setting": [{"profile_id": profile, "ns": "gist", "key": "theme", "type": "i", "value": "2"}],
        "comment": [{"profile_id": profile, "id": f"k{n}", "thread": c, "text": "Hi", "mine": 1, "created_at": 1, "updated_at": 1, "got_at": 1}],
        "pending_effect": [{"profile_id": profile, "kind": "notification", "key": "comments:c", "seq": 1, "payload": "", "created_at": 1}],
    }


def merged(*parts):
    out = {}
    for p in parts:
        for t, rows in p.items():
            out.setdefault(t, []).extend(rows)
    return out


PROFILES = [{"id": "", "name": "Personal", "position": 0}, {"id": "w1", "name": "Work", "position": 1},
            {"id": "h1", "name": "Home", "position": 1}]
BASE = merged({"profile": PROFILES, "app_state": [{"key": "currentProfile", "value": "w1"}, {"key": "other", "value": "x"}]},
              keep("", 1), keep("w1", 2))


def with_(**tables):
    return dict(BASE, **tables)


def call(fn, **args):
    return {"call": fn, "args": args}


cases = [
    {"about": "every profile, in order (ties in the order they were added)", "request": call("profiles.all")},
    {"about": "the first profile is there before it has a row", "tables": with_(profile=PROFILES[1:]), "request": call("profiles.all")},
    {"about": "adding one: last, its name trimmed", "request": call("profiles.add", profileId="n1", name="  Gym ")},
    {"about": "adding one with a blank name: Profile", "request": call("profiles.add", profileId="n2", name="   ")},
    {"about": "adding the very first besides the original", "tables": with_(profile=[]), "request": call("profiles.add", profileId="n3", name="Work")},
    {"about": "renaming one", "request": call("profiles.rename", profileId="w1", name=" Office ")},
    {"about": "renaming to nothing: unchanged", "request": call("profiles.rename", profileId="w1", name="  ")},
    {"about": "renaming the first profile before it has a row gives it one", "tables": with_(profile=PROFILES[1:]),
     "request": call("profiles.rename", profileId="", name="Me")},
    {"about": "renaming one that isn't there: nothing", "request": call("profiles.rename", profileId="nope", name="Ghost")},
    {"about": "deleting one takes everything it kept, and nothing else", "request": call("profiles.delete", profileId="w1")},
    {"about": "the profile you're on", "request": call("profiles.current")},
    {"about": "the profile you were on is gone: the first", "tables": with_(app_state=[{"key": "currentProfile", "value": "gone"}]),
     "request": call("profiles.current")},
    {"about": "never chosen: the first", "tables": with_(app_state=[]), "request": call("profiles.current")},
    {"about": "choosing one", "request": call("profiles.setCurrent", profileId="h1")},
    {"about": "choosing one that isn't there: nothing", "request": call("profiles.setCurrent", profileId="nope")},
    {"about": "a device-wide value", "request": call("state.get", key="other")},
    {"about": "one that isn't set", "request": call("state.get", key="missing")},
    {"about": "setting one", "request": call("state.set", key="other", value="y")},
    {"about": "removing one", "request": call("state.set", key="other", value=None)},
    {"about": "adding one needs an id", "request": call("profiles.add", name="No id")},
]
for x in cases:
    x.setdefault("tables", BASE)

out = {"about": "Profiles and device-wide values on the database (CONTRACT.md, \"Calls on the database\"). Written by "
                "make_profiles.py; answers and what's after by the Go core's golden test; checked by the Kotlin core "
                "(the reference).", "cases": cases}
with open("profiles.json", "w") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
    f.write("\n")

#!/usr/bin/env python3
"""Writes the inputs of backup.json: backups as data (package backup through commands in Go;
Backup in the Kotlin core). Export cases start from check-ins (written by the core under
test), results and comments; parse and plan cases are about the request alone. Answers are
filled in by the Go core's golden test (cd shared/core && go test -ldflags=-checklinkname=0
./commands -update); the Kotlin core (BackupVectorsTest) is the reference.
"""
import json

DAILY = {"kind": "daily", "days": []}


def checkin(id, name, **kw):
    c = {"id": id, "name": name, "times": ["07:00"], "repeat": DAILY, "enabled": True, "aboutYesterday": False,
         "soundUri": "", "soundTitle": "", "background": {"kind": "none", "intervalSec": 10, "caption": ""},
         "steps": [], "events": [], "category": "", "commitment": "strict", "voiceSource": "text", "voiceText": "",
         "voiceHeadphonesOnly": True, "snoozeMinutes": 10}
    c.update(kw)
    return c


MORNING = checkin("c1", "Morning", steps=[{"id": "q", "kind": "questions", "questions": [
    {"id": "water", "text": "Water?", "yesIsGood": True}, {"id": "w", "text": "Weight?", "yesIsGood": False, "type": "number"}]}])
TASK = checkin("t1", "Call mum", task=True, enabled=False, backlogAt=10)
NOTE = checkin("n1", "Packing list", note=True, times=[])
POINTS = checkin("c2", "Evening", seeNote="n1")
LINKED = checkin("l1", "Jess's walk", linkedFrom="L1/w9")
PLAIN = checkin("c3", "Stretch")
ALL = [MORNING, TASK, NOTE, POINTS, LINKED, PLAIN]

SLOTS = [
    {"checkinId": "c1", "day": "2026-12-02", "time": "07:00", "slot": {"s": "answered", "a": {"water": True}, "early": False, "v": {"w": "182.4"}}},
    {"checkinId": "c1", "day": "2026-12-01", "time": "07:00", "slot": {"s": "skipped", "a": {}, "early": False, "w": 5}},
    {"checkinId": "c3", "day": "2026-12-01", "time": "07:00", "slot": {"s": "done", "a": {}, "early": True}},
    {"checkinId": "t1", "day": "2026-12-01", "time": "07:00", "slot": {"s": "rang", "a": {}, "early": False, "rangAt": 9}},
]


def comment(id, thread, text, mine, name="Jess", via="", at=1000, deleted=False):
    return {"id": id, "thread": thread, "text": text, "name": name, "mine": mine, "via": via, "at": at,
            "updatedAt": at, "deleted": deleted, "gotAt": at}


COMMENTS = [comment("k1", "c1", "Nice one", False, via="L1", at=2000), comment("k2", "c1", "Thanks", True, name="Me", at=2100),
            comment("k3", "c1", "", True, deleted=True, at=1500), comment("k4", "L1/w9", "Lovely", True, at=3000),
            comment("k5", "c3", "Stretch more", False, at=4000)]


def call(fn, **args):
    return {"call": "backup." + fn, "args": {"profile": "p", **args}}


def export(choices):
    return call("export", myName="Gary", exportedAt="2026-12-05T12:00:00Z",
                choices=[{"checkinId": i, "withHistory": h} for i, h in choices])


def root(**kw):
    r = {"format": "gist-backup", "version": 6, "exportedAt": "2026-12-05T12:00:00Z", "checkins": [MORNING, PLAIN]}
    r.update(kw)
    return r


def parse(r):
    return call("parse", root=r)


def plan(local, file, imports, newIds=None):
    return call("plan", local=local, file=file, imports=[{"checkinId": i, "mode": m, "withHistory": True} for i, m in imports],
                newIds=newIds or [f"new{i}" for i in range(len(imports))])


cases = [
    {"about": "export: everything with history; notes and comments make it version 6",
     "request": export([(c["id"], True) for c in ALL])},
    {"about": "export: without history no results or comments; a task makes it version 5",
     "request": export([("t1", False), ("c3", False)])},
    {"about": "export: nothing newer: version 4", "request": export([("c3", False)])},
    {"about": "export: history but no comments", "request": export([("c3", True), ("t1", True)])},
    {"about": "export: a check-in added from a connection takes its connection's thread", "request": export([("l1", True)])},
    {"about": "export: one that isn't there is left out", "request": export([("nope", True), ("c3", False)])},
    {"about": "parse: a good file", "request": parse(root(
        entries={"2026-12-01": {"c1": {"07:00": {"s": "done", "a": {}, "early": False}}}, "2026-12-02": {}},
        comments={"c1": [{"id": "k1", "text": "Hi", "name": "Jess", "mine": False, "via": "", "at": 1, "updatedAt": 1}]}))},
    {"about": "parse: no entries or comments", "request": parse({"format": "gist-backup", "version": 3, "checkins": [PLAIN]})},
    {"about": "parse: entries that aren't an object read as none", "request": parse(root(entries="nothing"))},
    {"about": "parse: not a backup", "request": parse({"format": "something-else", "version": 6, "checkins": []})},
    {"about": "parse: not even an object", "request": parse([1, 2, 3])},
    {"about": "parse: from a newer Gist", "request": parse(root(version=7))},
    {"about": "parse: from a Gist too old", "request": parse(root(version=2))},
    {"about": "parse: no version", "request": parse({"format": "gist-backup", "checkins": []})},
    {"about": "parse: no check-ins", "request": parse({"format": "gist-backup", "version": 6})},
    {"about": "parse: a check-in without an id", "request": parse(root(checkins=[{"name": "No id"}]))},
    {"about": "parse: the same check-in twice", "request": parse(root(checkins=[PLAIN, dict(PLAIN, name="Again")]))},
    {"about": "parse: a day that isn't an object", "request": parse(root(entries={"2026-12-01": "done"}))},
    {"about": "parse: comments that aren't a list", "request": parse(root(comments={"c1": "Hi"}))},
    {"about": "parse: a comment that isn't an object", "request": parse(root(comments={"c1": ["Hi"]}))},
    {"about": "plan: new ones keep their id and name when free",
     "request": plan([MORNING], [PLAIN, TASK], [("c3", "update"), ("t1", "new")])},
    {"about": "plan: a new one whose id is taken by another name gets a new id",
     "request": plan([checkin("c3", "Something else")], [PLAIN], [("c3", "new")])},
    {"about": "plan: updating and replacing yours, matched by id, else by name whatever the case",
     "request": plan([MORNING, checkin("x9", "STRETCH")], [MORNING, PLAIN], [("c1", "update"), ("c3", "replace")])},
    {"about": "plan: copies get a new id and an (imported) name, then (imported 2)",
     "request": plan([MORNING], [MORNING, dict(MORNING, id="c7")], [("c1", "copy"), ("c7", "copy")])},
    {"about": "plan: each choice sees the ones before it",
     "request": plan([], [PLAIN, dict(PLAIN, id="c8")], [("c3", "new"), ("c8", "update")])},
    {"about": "plan: a check-in that isn't in the file is skipped",
     "request": plan([MORNING], [PLAIN], [("nope", "new"), ("c3", "new")])},
]
for x in cases:
    x["checkins"], x["slots"], x["comments"] = ALL, SLOTS, COMMENTS

out = {"about": "Backups as data (CONTRACT.md, \"Calls on the database\"): export, parse and plan. Written by "
                "make_backup.py; answers by the Go core's golden test; checked by the Kotlin core (the reference).",
       "cases": cases}
with open("backup.json", "w") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
    f.write("\n")

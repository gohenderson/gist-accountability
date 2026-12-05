#!/usr/bin/env python3
"""Writes the inputs of checkins.json: the database calls on check-ins, the waiting list and
deletions (package checkins through commands in Go; CheckinRows, PendingRows and DeletedRows
through Checkins in the Kotlin core). Each case starts from check-ins (canonical stored form),
written by the core under test, plus pending, deleted and comment rows; then a request. The
answers and every table after are filled in by the Go core's golden test
(cd shared/core && go test -ldflags=-checklinkname=0 ./commands -update); the Kotlin core
(CheckinsVectorsTest, real SQLite) is the reference, and the emulator runs them through Go.
"""
import json

REPEAT_DAILY = {"kind": "daily", "days": []}


def checkin(id, name, **kw):
    c = {"id": id, "name": name, "times": [], "repeat": REPEAT_DAILY, "enabled": True, "aboutYesterday": False,
         "soundUri": "", "soundTitle": "", "background": {"kind": "none", "intervalSec": 10, "caption": ""},
         "steps": [], "events": [], "category": "", "commitment": "strict", "voiceSource": "text", "voiceText": "",
         "voiceHeadphonesOnly": True, "snoozeMinutes": 10}
    c.update(kw)
    return c


MORNING = checkin(
    "c1", "Morning", category="Routine", soundUri="content://media/alarm/7", soundTitle="Bells",
    repeat={"kind": "weekly", "days": [1, 2, 3, 4, 5]}, aboutYesterday=True, snoozeMinutes=15,
    background={"kind": "slideshow", "intervalSec": 20, "caption": "You've got this"},
    times=["07:00", {"t": "21:30", "days": {"kind": "monthly", "days": [1, 15, -1]}, "where": "at",
                     "place": {"name": "Home", "lat": 40.7128, "lon": -74.006, "radiusM": 200}}],
    events=[{"kind": "arrive", "where": "anywhere", "oncePerDay": True, "minRunMinutes": 0,
             "days": {"kind": "weekly", "days": [1, 3, 5]}, "place": {"name": "Gym", "lat": 40.75, "lon": -73.99, "radiusM": 300},
             "windowStart": "06:00", "windowEnd": "09:30"}],
    steps=[{"id": "m1", "kind": "math", "mathCount": 5, "mathLevel": 3},
           {"id": "s1", "kind": "scan", "scanCode": "GIST-SINK-1", "scanLabel": "Sink"},
           {"id": "q1", "kind": "questions", "questions": [
               {"id": "water", "text": "Water?", "yesIsGood": True},
               {"id": "weight", "text": "Weight?", "yesIsGood": False, "type": "number"}]},
           {"id": "p1", "kind": "pickTasks", "pickCount": 4}],
    sharedWith=["L2", "L1"], updatedAt=1700)
TASK = checkin(
    "t1", "Call mum", soundUri="silent", task=True, enabled=False, backlogAt=1200, followsUp="t0", assignee="Jess",
    description="About Sunday", timeCommitment="minutes", doneBy="me", times=["18:00"], commitment="soft")
NOTE = checkin("n1", "Packing list", note=True, soundUri="quiet", seeNote="n0", linkedFrom="L1/x", linkedAssignee="Gary",
               linkedGone=True, linkedDoneAt=1500, voiceSource="clip")
ONCE = checkin("o1", "Dentist", repeat={"kind": "once", "days": [], "date": "2026-12-24"}, times=["09:15"], doneAt=1900)

BASE = [MORNING, TASK, NOTE, ONCE]
OTHER = [checkin("c1", "Another profile's", times=["06:00"])]
PENDING = [{"profile": "p", "checkinId": "c1", "day": "2026-12-01", "time": "07:00", "practice": False},
           {"profile": "p", "checkinId": "t1", "day": "2026-12-01", "time": "18:00", "practice": True}]
DELETED = [{"profile": "p", "id": "x1", "at": 1000}]
COMMENTS = [{"profile": "p", "id": "k1", "thread": "x1"}, {"profile": "p", "id": "k2", "thread": "c1"},
            {"profile": "q", "id": "k3", "thread": "x1"}]


def call(fn, **args):
    return {"call": fn, "args": {"profile": "p", **args}}


edited = dict(MORNING, name="Morning, earlier", times=["06:30"], soundUri="quiet", sharedWith=[], steps=[MORNING["steps"][2]])
cases = [
    {"about": "reading check-ins: every field, triggers, steps, questions and shares", "request": call("checkins.read")},
    {"about": "another profile's are its own", "request": {"call": "checkins.read", "args": {"profile": "q"}}},
    {"about": "none yet", "request": {"call": "checkins.read", "args": {"profile": "nobody"}}},
    {"about": "writing replaces the list in its new order; a deleted one's comments go", "request": call(
        "checkins.write", checkins=[TASK, edited, ONCE], gone=["n1", "x1"])},
    {"about": "a check-in that isn't a task keeps when it went to the backlog; vibrate only", "request": call(
        "checkins.write", checkins=[checkin("c9", "Old task", backlogAt=55, soundUri="silent")], gone=[])},
    {"about": "writing nothing leaves none", "request": call("checkins.write", checkins=[], gone=[])},
    {"about": "a check-in that can't be read is refused", "request": call("checkins.write", checkins=["not one"], gone=[])},
    {"about": "the waiting list, in order", "request": call("pending.read")},
    {"about": "writing the waiting list: each once, in order", "request": call("pending.write", pending=[
        {"checkinId": "o1", "day": "2026-12-02", "time": "09:15", "practice": False},
        {"checkinId": "c1", "day": "2026-12-02", "time": "07:00", "practice": False},
        {"checkinId": "o1", "day": "2026-12-02", "time": "09:15", "practice": False},
        {"checkinId": "o1", "day": "2026-12-02", "time": "09:15", "practice": True}])},
    {"about": "what was deleted", "request": call("deleted.read")},
    {"about": "writing what was deleted replaces it", "request": call("deleted.write", deleted=[["c7", 70], ["c8", 80]])},
]
for x in cases:
    x["checkins"] = {"p": BASE, "q": OTHER}
    x["pending"], x["deleted"], x["comments"] = PENDING, DELETED, COMMENTS

out = {"about": "Check-ins, the waiting list and deletions on the database (CONTRACT.md, \"Calls on the database\"). "
                "Each case: check-ins per profile (written by the core under test), pending, deleted and comment rows, a "
                "request, its answer and every table after. Written by make_checkins.py; answers and tables by the Go "
                "core's golden test; checked by the Kotlin core (the reference).", "cases": cases}
with open("checkins.json", "w") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
    f.write("\n")

#!/usr/bin/env python3
"""Writes the inputs of results.json: the database calls on check-in results (package results
through commands in Go, Results in the Kotlin core), each with the slot_result and answer rows
before it. The answers and rows after are filled in by the Go core's golden test
(cd shared/core && go test -ldflags=-checklinkname=0 ./commands -update); the Kotlin core
(ResultsVectorsTest, on a real SQLite) is the reference and checks every one, and the emulator
runs them through the Go core on Android's SQLite.

Rows: slots {profile, checkinId, day, time, status, early, soft, rangAt, tookStart, tookSteps,
changedAt, extra}; answers {profile, checkinId, day, time, question, yesNo, value}.
"""
import json


def slot(c, day, time, status, early=0, soft=0, rang=None, start=None, steps=None, changed=None, extra=None, profile="p"):
    return {"profile": profile, "checkinId": c, "day": day, "time": time, "status": status, "early": early, "soft": soft,
            "rangAt": rang, "tookStart": start, "tookSteps": steps, "changedAt": changed, "extra": extra}


def ans(c, day, time, q, yes=None, value=None, profile="p"):
    return {"profile": profile, "checkinId": c, "day": day, "time": time, "question": q, "yesNo": yes, "value": value}


SLOTS = [
    slot("c1", "2026-12-01", "07:00", "answered", early=1, start=12, steps=95, changed=1000),
    slot("c1", "2026-12-01", "21:00", "rang", rang=5000),
    slot("c1", "2026-12-02", "07:00", "done", soft=1, steps=30, extra='{"mood":"good","z":{"x":[1,2.5]},"note":"a/b"}'),
    slot("c2", "2026-12-01", "08:00", "skipped", changed=2000),
    slot("c1", "2026-12-01", "07:00", "done", profile="q"),
]
ANSWERS = [
    ans("c1", "2026-12-01", "07:00", "q1", yes=1),
    ans("c1", "2026-12-01", "07:00", "q2", yes=0),
    ans("c1", "2026-12-01", "07:00", "w", value="182.4"),
    ans("c1", "2026-12-01", "07:00", "n", value="Felt fine, slept 7h"),
    ans("c1", "2026-12-01", "07:00", "e", value=""),
    ans("c1", "2026-12-01", "07:00", "both", yes=1, value="12"),
    ans("c1", "2026-12-01", "07:00", "q1", yes=1, profile="q"),
]


def call(fn, **args):
    return {"call": "results." + fn, "args": {"profile": "p", **args}}


def at(c, day, time, s):
    return {"checkinId": c, "day": day, "time": time, "slot": s}


cases = [
    {"about": "one check-in's results: answers, values, how long, when rung, kept extras", "request": call("query", checkinId="c1")},
    {"about": "one day, every check-in", "request": call("query", day="2026-12-01")},
    {"about": "one time", "request": call("query", checkinId="c1", day="2026-12-01", time="21:00")},
    {"about": "none", "request": call("query", checkinId="nothing")},
    {"about": "everything in the profile", "request": call("query")},
    {"about": "a slot from JSON: values as Kotlin keeps them, answers read loosely, extras kept", "request": call("put", slots=[
        at("c3", "2026-12-03", "06:30", {"s": "answered", "a": {"q1": True, "q2": "true", "q3": 0}, "early": False,
                                          "v": {"w": 182.40, "big": 1e3, "neg": -0.50, "txt": "12 kg", "int": 7, "no": True, "nul": None},
                                          "w": 123, "soft": True, "rangAt": 99, "took": {"steps": 40, "start": 3},
                                          "mood": "fine", "deep": {"list": [1, "two", {"three": 3}]}, "url": "a/b"})])},
    {"about": "a slot with only what's needed: answered, nothing else", "request": call("put", slots=[at("c3", "2026-12-03", "06:30", {})])},
    {"about": "how long without steps isn't kept; rangAt without a number is 0", "request": call("put", slots=[
        at("c3", "2026-12-03", "06:30", {"s": "rang", "took": {"start": 5}, "rangAt": "soon"})])},
    {"about": "writing over a slot replaces it and its answers", "request": call("put", slots=[
        at("c1", "2026-12-01", "07:00", {"s": "done", "a": {"q9": False}, "early": False})])},
    {"about": "several, replacing a check-in's history", "request": call("put", replace="c1", slots=[
        at("c1", "2026-12-05", "07:00", {"s": "done", "a": {}, "early": False, "w": 7}),
        at("c1", "2026-12-06", "07:00", {"s": "skipped", "a": {}, "early": False})])},
    {"about": "several, merged into what's there", "request": call("put", slots=[
        at("c2", "2026-12-02", "08:00", {"s": "done", "a": {}, "early": True}),
        at("c1", "2026-12-01", "21:00", {"s": "answered", "a": {"q1": True}, "early": False, "v": {"w": "80"}})])},
    {"about": "forgetting one time", "request": call("delete", checkinId="c1", day="2026-12-01", time="07:00")},
    {"about": "forgetting a day", "request": call("delete", checkinId="c1", day="2026-12-01")},
    {"about": "forgetting a check-in's history", "request": call("delete", checkinId="c1")},
    {"about": "forgetting needs a check-in", "request": call("delete", day="2026-12-01")},
    {"about": "a slot that isn't an object is refused", "request": call("put", slots=[at("c1", "2026-12-01", "07:00", "done")])},
]
for x in cases:
    x["slots"], x["answers"] = SLOTS, ANSWERS

out = {"about": "Check-in results on the database (CONTRACT.md, \"Calls on the database\"): each case's rows, a "
                "request, its answer and the rows after. Written by make_results.py; answers and rows after by "
                "the Go core's golden test; checked by the Kotlin core (the reference).", "cases": cases}
with open("results.json", "w") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
    f.write("\n")

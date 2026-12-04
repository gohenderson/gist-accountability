#!/usr/bin/env python3
"""Writes the inputs of models.json: stored check-ins in every form the apps have written (the
shared sample backups' check-ins, older forms, and odd values), each with the canonical form it
must come back as. The canonical forms are filled in by the Go core's golden test
(cd shared/core && go test ./model -update), and the Kotlin core (android/core
ModelVectorsTest) checks every one of them: Kotlin's parseCheckin and checkinJson are the
reference. Ids written as "*" are ones the reader makes up (8 hex digits).

Run it from this folder: python3 make_models.py, then the Go test with -update.
"""
import datetime
import json
import os

import yaml


def plain(o):
    if isinstance(o, dict):
        return {str(k): plain(v) for k, v in o.items()}
    if isinstance(o, list):
        return [plain(v) for v in o]
    if isinstance(o, (datetime.date, datetime.datetime)):
        return o.isoformat()
    return o


HOME = {"name": "Home", "lat": 40.7128, "lon": -74.006, "radiusM": 200}
cases = []
for f in ("every-feature.yaml", "notes.yaml", "tasks.yaml"):
    for c in plain(yaml.safe_load(open(os.path.join("..", "..", "backups", f))))["checkins"]:
        cases.append({"about": f"{f}: {c['id']}", "input": c})

cases += [
    {"about": "only an id", "input": {"id": "x"}},
    {"about": "an old one-off task", "input": {"id": "t1", "name": "Dentist", "times": ["09:00", "08:00", "09:00"],
                                               "repeat": {"kind": "once", "date": "2026-12-24"}}},
    {"about": "old steps kept on the check-in", "input": {"id": "l1", "steps": ["questions", "math"], "mathCount": 2, "mathLevel": 7,
                                                          "questions": [{"id": "q1", "text": "Ok?", "yesIsGood": True}],
                                                          "scanCode": "ABC", "scanLabel": "Sink"}},
    {"about": "old steps: math only", "input": {"id": "l2", "mathCount": 0, "steps": ["math"]}},
    {"about": "an old event trigger", "input": {"id": "g1", "times": ["07:00"], "repeat": {"kind": "weekly", "days": [1, 2]},
                                                "trigger": {"kind": "arrive", "place": HOME, "windowStart": "06:00", "windowEnd": "10:00"}}},
    {"about": "an old place condition", "input": {"id": "g2", "times": ["19:30", "07:00"],
                                                  "trigger": {"kind": "time", "where": "away", "place": HOME}}},
    {"about": "an old trigger beside events", "input": {"id": "g3", "times": ["07:00"], "events": [],
                                                        "trigger": {"kind": "leave", "place": HOME}}},
    {"about": "odd values", "input": {
        "id": "o1", "name": None, "enabled": "false", "snoozeMinutes": 7, "commitment": "lazy", "soft": True,
        "voiceSource": "x", "background": {"kind": "gif", "intervalSec": 99999, "caption": "c"},
        "timeCommitment": "year", "category": "  Health  ", "sharedWith": ["b", "a", "b"], "linkedDoneAt": None,
        "doneAt": "123", "task": True, "note": True, "backlogAt": 5,
        "steps": [{"kind": "math", "mathCount": 500, "mathLevel": 0}, {"kind": "dance"},
                  {"id": "q", "kind": "questions", "questions": [{"text": "  "}, {"id": "k", "text": "Fine?", "type": "emoji"}, 3]},
                  {"kind": "pickTasks", "pickCount": 0}, {"id": "s", "kind": "scan"}],
        "events": [{"kind": "time"}, {"kind": "run-for", "minRunMinutes": 30.7}, "x"],
        "times": ["7:5", {"t": "25:00"}, {"t": "06:00", "where": "at"}, {"t": "06:00", "where": "at"}, 7,
                  {"t": "06:00", "where": "at", "place": HOME}, {"t": "05:00", "days": {"kind": "monthly", "days": [31, -1, 40]}}],
        "repeat": "every day"}},
    {"about": "a task in the backlog", "input": {"id": "b1", "task": True, "enabled": False, "backlogAt": 1700000000000,
                                                 "updatedAt": 1700000000001, "followsUp": "x", "seeNote": "n1",
                                                 "assignee": "me", "linkedFrom": "lk/src", "linkedAssignee": "you",
                                                 "linkedGone": True, "doneBy": "Jess", "description": "Buy milk",
                                                 "timeCommitment": "minutes", "voiceText": "Hi", "commitment": "voice",
                                                 "voiceSource": "clip", "voiceHeadphonesOnly": False, "snoozeMinutes": 30}},
]
errors = [{"about": "no id", "input": {"name": "x"}}, {"about": "a null id", "input": {"id": None}},
          {"about": "not an object", "input": [1, 2]},
          {"about": "an old question without an id", "input": {"id": "e", "questions": [{"text": "Ok?"}]}}]

path = "models.json"
old = json.load(open(path)) if os.path.exists(path) else {}
known = {c["about"]: c.get("canonical") for c in old.get("cases", [])}
for c in cases:
    c["canonical"] = known.get(c["about"])
out = {"about": __doc__.strip().split("\n")[0], "cases": cases, "errors": errors}
with open(path, "w") as f:
    json.dump(out, f, indent=1, ensure_ascii=False)
    f.write("\n")
print(len(cases), "cases,", len(errors), "errors")

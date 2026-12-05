#!/usr/bin/env python3
"""Writes the inputs of comments.json: the database calls on comments (package commands in Go,
Comments in the Kotlin core), each with the comment and pending_effect rows before it. The
answers and the rows after are filled in by the Go core's golden test
(cd shared/core && go test -ldflags=-checklinkname=0 ./commands -update), and the Kotlin core
(android/core CommentsVectorsTest, on a real SQLite) checks every one: Kotlin's Comments is the
reference. The emulator runs them through the Go core on Android's SQLite too.

Rows: comments {profile, id, thread, text, name, mine, via, at, updatedAt, deleted, gotAt};
effects {profile, kind, key, seq, payload, createdAt, failures}.

Run it from this folder: python3 make_comments.py, then the Go test with -update.
"""
import json


def c(id, thread, text, name="Me", mine=True, via="", at=1000, updated=None, deleted=False, got=None, profile="p"):
    return {"profile": profile, "id": id, "thread": thread, "text": text, "name": name, "mine": mine, "via": via,
            "at": at, "updatedAt": at if updated is None else updated, "deleted": deleted, "gotAt": at if got is None else got}


BASE = [
    c("k1", "c1", "Hello", at=1000),
    c("k2", "c1", "Hi back", name="Jess", mine=False, via="L1", at=2000, got=2100),
    c("k3", "c1", "", at=1500, updated=1600, deleted=True),
    c("k4", "L1/x", "On hers", at=3000),
    c("k5", "c1", "Another profile's", at=500, profile="q"),
]


def j(o):
    return json.dumps(o, ensure_ascii=False)


def call(fn, **args):
    return {"call": "comments." + fn, "args": {"profile": "p", **args}}


cases = [
    {"about": "every comment, tombstones too, oldest first", "request": call("all")},
    {"about": "a thread's comments, without deleted ones", "request": call("on", thread="c1")},
    {"about": "a thread with none", "request": call("on", thread="nothing")},
    {"about": "one comment", "request": call("get", id="k2")},
    {"about": "one that isn't there", "request": call("get", id="nope")},
    {"about": "another profile's isn't seen", "request": call("get", id="k5")},
    {"about": "adding one: trimmed", "request": call("add", thread="c2", text="  Nice one\n", id="n1", name="Gary", now=5000)},
    {"about": "adding a blank one: nothing", "request": call("add", thread="c2", text="  \n\t", id="n2", name="Gary", now=5000)},
    {"about": "adding one with emoji and an accent", "request": call("add", thread="c1", text="Café ☕ 👍🏽", id="n3", name="Gary", now=5001)},
    {"about": "editing yours: the change is always later", "request": call("edit", id="k1", text="Hello there ", now=900)},
    {"about": "editing someone else's: no", "request": call("edit", id="k2", text="Mine now", now=9000)},
    {"about": "editing to the same text: no", "request": call("edit", id="k1", text=" Hello ", now=9000)},
    {"about": "editing to nothing: no", "request": call("edit", id="k1", text="  ", now=9000)},
    {"about": "editing a deleted one: no", "request": call("edit", id="k3", text="Back", now=9000)},
    {"about": "deleting yours leaves a blank tombstone", "request": call("delete", id="k1", now=7000)},
    {"about": "deleting someone else's: no", "request": call("delete", id="k2", now=7000)},
    {"about": "deleting one already deleted: no", "request": call("delete", id="k3", now=7000)},
    {"about": "restoring a copy: new ids by position, blanks skipped, defaults", "request": call(
        "restore", thread="c9", keepIds=False, newIds=["a", "b", "c", "d", "e", "f"], now=9000,
        list=[{"id": "f1", "text": "  A ", "name": "Me", "mine": True, "at": 10, "updatedAt": 12},
              {"id": "", "text": "no id"},
              {"id": "f3", "text": "   "},
              "not an object",
              {"id": "f5", "text": "B", "name": "N" * 120, "via": "L2"},
              {"id": "f6", "text": "x" * 4005, "at": "77"}])},
    {"about": "restoring onto the same thread: only newer ones, on that thread", "request": call(
        "restore", thread="c1", keepIds=True, newIds=[], now=9000,
        list=[{"id": "k2", "text": "Edited", "name": "Jess", "mine": False, "via": "L1", "at": 2000, "updatedAt": 2500},
              {"id": "k1", "text": "Older", "at": 1000, "updatedAt": 900},
              {"id": "k1x", "text": "New here", "at": 1200},
              {"id": "k4", "text": "On another thread", "updatedAt": 99999}])},
    {"about": "your devices: the later change wins, someone else's new ones are news", "request": call(
        "takeDeviceItems", gone=["gone1"], now=8000, items=[
            ["k:z1", j({"id": "z1", "thread": "c1", "text": "From Jess, via my tablet", "name": "Jess", "mine": False, "via": "L1", "at": 4000, "updatedAt": 4000})],
            ["k:k1", j({"id": "k1", "thread": "c1", "text": "Hello, edited", "name": "Me", "mine": True, "via": "", "at": 1000, "updatedAt": 5000})],
            ["k:k2", j({"id": "k2", "thread": "c1", "text": "Older", "name": "Jess", "mine": False, "via": "L1", "at": 2000, "updatedAt": 1000})],
            ["x:k9", j({"id": "k9", "thread": "c1", "text": "Not a comment item"})],
            ["k:bad", "not json"],
            ["k:noid", j({"thread": "c1", "text": "No id"})],
            ["k:g1", j({"id": "g1", "thread": "gone1", "text": "On something deleted", "mine": False, "at": 4000})],
            ["k:z2", j({"id": "z2", "thread": "c3", "text": "", "name": "Jess", "mine": False, "deleted": True, "at": 4000})],
            ["k:z3", j({"id": "z3", "thread": "c1", "text": "Mine, from my tablet", "mine": True, "at": 4100})],
            ["k:z4", j({"id": "z4", "thread": "c3", "text": "Jess again", "name": "Jess", "mine": False, "at": "4200"})]])},
    {"about": "your devices: news adds to a notification still waiting", "effects": [
        {"profile": "p", "kind": "notification", "key": "comments:c1", "seq": 3, "payload": j({"v": 1, "thread": "c1", "ids": ["k2"]}), "createdAt": 50, "failures": 1}],
     "request": call("takeDeviceItems", gone=[], now=8000, items=[
         ["k:z1", j({"id": "z1", "thread": "c1", "text": "One", "name": "Jess", "mine": False, "at": 4000})],
         ["k:z5", j({"id": "z5", "thread": "c1", "text": "Two", "name": "Jess", "mine": False, "at": 4001})],
         ["k:z6", j({"id": "k2", "thread": "c1", "text": "Again", "name": "Jess", "mine": False, "at": 2000, "updatedAt": 2001})]])},
    {"about": "your devices: nothing new", "request": call(
        "takeDeviceItems", gone=[], now=8000, items=[
            ["k:k1", j({"id": "k1", "thread": "c1", "text": "Hello", "mine": True, "at": 1000})]])},
    {"about": "what a connection gets", "request": call("linkItems", linkId="L1", shared=["c1"], myName="Gary")},
    {"about": "what another connection gets", "request": call("linkItems", linkId="L2", shared=[], myName="Gary")},
    {"about": "from a connection: only what came from it changes", "request": call(
        "takeLinkItems", linkId="L1", shared=["c1"], now=10000, items=[
            ["~c:j1", j({"on": "x", "item": "sender", "name": "Jess", "text": "On mine", "at": 6000})],
            ["~c:j2", j({"on": "c1", "item": "you", "name": "Jess", "text": "On yours", "at": 6100, "updatedAt": 6200})],
            ["~c:j3", j({"on": "c7", "item": "you", "name": "Jess", "text": "On one not shared", "at": 6100})],
            ["~c:k2", j({"on": "c1", "item": "you", "name": "Jess", "text": "Jess edited", "at": 2000, "updatedAt": 3000})],
            ["~c:k1", j({"on": "c1", "item": "you", "name": "Jess", "text": "Not hers", "at": 1000, "updatedAt": 99999})],
            ["~c:j4", j({"on": "x", "item": "sender", "name": "Jess", "text": "gone", "deleted": True, "at": 6300})],
            ["~c:", j({"on": "x", "item": "sender", "text": "No id"})],
            ["~c:j5", j({"item": "sender", "text": "On nothing"})],
            ["~c:j6", j({"on": "x", "item": "who", "text": "Unknown kind"})],
            ["k:j7", j({"on": "x", "item": "sender", "text": "A device item"})],
            ["~c:j8", j({"on": "x", "item": "sender", "name": "J" * 150, "text": "y" * 4010, "at": 6400})]])},
    {"about": "from another connection: it can't change the first one's", "request": call(
        "takeLinkItems", linkId="L2", shared=["c1"], now=10000, items=[
            ["~c:k2", j({"on": "c1", "item": "you", "name": "Bob", "text": "Bob's edit", "at": 2000, "updatedAt": 5000})]])},
]

for x in cases:
    x.setdefault("comments", BASE)
    x.setdefault("effects", [])

out = {"about": "Comments on the database (CONTRACT.md, \"Calls on the database\"): each case's rows, a "
                "request, its answer and the rows after. Written by make_comments.py; answers and rows "
                "after by the Go core's golden test; checked by the Kotlin core (the reference).",
       "cases": cases}
with open("comments.json", "w") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
    f.write("\n")

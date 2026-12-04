#!/usr/bin/env python3
"""Writes numbers.json: the shared test file for maths problems, stats and scores, start-page
grouping and run detection (android/core MathGen.kt, Stats.kt, Score.kt, Grouping.kt,
RunDetector.kt; shared/core mathgen, stats, grouping, rundetect).

The answers come from a plain model of the Kotlin rules; the Go core, the Kotlin core and the
emulator all check the file. Run it from this folder: python3 make_numbers.py
"""
import json

M64 = (1 << 64) - 1

# ---- SplitMix64 and problems ---------------------------------------------------------------


class Rng:
    def __init__(self, seed):
        self.s = seed & M64

    def next(self):
        self.s = (self.s + 0x9E3779B97F4A7C15) & M64
        z = self.s
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & M64
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & M64
        return z ^ (z >> 31)

    def between(self, lo, hi):
        return lo + self.next() % (hi - lo + 1)


r = Rng(0)
assert [r.next() for _ in range(3)] == [0xE220A8397B1DCDAF, 0x6E789E6AA1B965F4, 0x06C45D188009454F]


def signed(u):
    return u - (1 << 64) if u >= 1 << 63 else u


def problem(level, seed):
    r = Rng(seed)
    if level == 1:
        a, b = r.between(10, 99), r.between(10, 99)
        return {"text": f"{a} + {b}", "answer": a + b}
    if level == 2:
        a, b, c = r.between(10, 99), r.between(3, 9), r.between(10, 99)
        return {"text": f"{a} × {b} + {c}", "answer": a * b + c}
    if level == 3:
        a, b, c = r.between(11, 99), r.between(11, 99), r.between(100, 999)
        return {"text": f"{a} × {b} + {c}", "answer": a * b + c}
    a, b, c, d = r.between(101, 999), r.between(11, 99), r.between(11, 99), r.between(11, 99)
    return {"text": f"{a} × {b} + {c} × {d}", "answer": a * b + c * d}


SEEDS = [0, 1, -1, 42, 1 << 62, -(1 << 63), 1234567890123456789, -987654321]
rng = [{"seed": s, "next": [signed(x) for x in (lambda g: [g.next() for _ in range(5)])(Rng(s))]} for s in SEEDS]
problems = [{"level": lv, "seed": s, "problem": problem(lv, s)} for lv in (1, 2, 3, 4, 5, 0) for s in SEEDS]

# ---- stats (Stats.kt, Score.kt) ------------------------------------------------------------

QUESTIONS = [{"id": "q1", "yesIsGood": True, "type": "yesNo"}, {"id": "q2", "yesIsGood": False, "type": "yesNo"},
             {"id": "q3", "yesIsGood": False, "type": "number"}]


def res(status, answers=None, values=None, took=None):
    return {"status": status, "answers": answers or {}, "values": values or {}, "took": took}


RESULTS = {
    "2026-03-09": {"07:00": res("answered", {"q1": True, "q2": False}, {"q3": "182.4"}, {"start": 70, "steps": 185})},
    "2026-03-08": {"07:00": res("answered", {"q1": True, "q2": True}, {"q3": "180"}, {"start": None, "steps": 100}),
                   "21:00": res("skipped")},
    "2026-03-07": {"07:00": res("skipped"), "21:00": res("skipped")},
    "2026-03-06": {"07:00": res("rang")},
    "2026-03-05": {"07:00": res("answered", {"q1": True}, {"q3": "  "}, {"start": 30, "steps": 60}),
                   "21:00": res("answered", {"q1": True, "q2": False}, {"q3": "7"}, {"start": 50, "steps": 81})},
    "2026-03-04": {"07:00": res("done"), "21:00": res("dismissed")},
    "2026-03-03": {"07:00": res("answered", {"q1": True, "q2": False, "q3": False}, {})},
    "2026-03-02": {},
}
DAYS = ["2026-03-10", "2026-03-09", "2026-03-08", "2026-03-07", "2026-03-06", "2026-03-05", "2026-03-04",
        "2026-03-03", "2026-03-02", "2026-03-01"]


def on_track(q, r):  # Question.onTrack: (on track, known)
    if q["type"] != "yesNo" and q["id"] in r["values"]:
        return r["values"][q["id"]].strip() != "", True
    if q["id"] in r["answers"]:
        return r["answers"][q["id"]] == q["yesIsGood"], True
    return False, False


def day_mark(q, day):
    counted = [r for r in day.values() if r["status"] != "skipped"]
    if any(r["status"] == "rang" for r in counted):
        return "OFF_TRACK"
    marks = [ok for ok, known in (on_track(q, r) for r in counted) if known]
    if any(not m for m in marks):
        return "OFF_TRACK"
    if marks:
        return "ON_TRACK"
    if any(r["status"] == "skipped" for r in day.values()):
        return "SKIPPED"
    return "NONE"


def logged(results, days):
    return [d for d in days if d in results and any(r["status"] != "skipped" for r in results[d].values())]


def day_on_track(qs, day):
    return all(day_mark(q, day) != "OFF_TRACK" for q in qs) and not any(r["status"] == "rang" for r in day.values())


def score(qs, results, days):
    lg = logged(results, days)
    return None if not lg else sum(1 for d in lg if day_on_track(qs, results[d])) / len(lg)


def timing(results, days):
    out = []
    for d in days:
        took = [r["took"] for r in results.get(d, {}).values() if r["took"] is not None]
        if not took:
            continue
        starts = [t["start"] for t in took if t["start"] is not None]
        out.append({"day": d, "start": sum(starts) // len(starts) if starts else None,
                    "steps": sum(t["steps"] for t in took) // len(took)})
    return out


def plain_average(v):  # Kotlin's average(): added in order (Python's sum() compensates)
    if not v:
        return None
    total = 0.0
    for x in v:
        total += x
    return total / len(v)


def median(v):
    if not v:
        return None
    s = sorted(v)
    return s[len(s) // 2] if len(s) % 2 else (s[len(s) // 2 - 1] + s[len(s) // 2]) // 2


marks = [{"question": q["id"], "day": d, "mark": day_mark(q, RESULTS[d])} for q in QUESTIONS for d in RESULTS]
stats = {
    "questions": QUESTIONS, "results": RESULTS, "days": DAYS, "marks": marks,
    "onTrack": [{"day": d, "onTrack": day_on_track(QUESTIONS, RESULTS[d])} for d in RESULTS],
    "logged": logged(RESULTS, DAYS),
    "scores": [{"days": DAYS[:n], "score": score(QUESTIONS, RESULTS, DAYS[:n])} for n in (0, 1, 3, 7, 10)] +
              [{"days": DAYS, "questions": [], "score": score([], RESULTS, DAYS)}],
    "timing": timing(RESULTS, DAYS),
    "medians": [{"values": v, "median": median(v)} for v in ([], [5], [3, 1, 2], [4, 1, 3, 2], [10, 11], [7, 7, 1, 100])],
    "averages": [{"scores": v, "average": plain_average([x for x in v if x is not None])}
                 for v in ([], [None], [0.5], [1.0, None, 0.25], [0.1, 0.2, 0.3])],
}

# ---- grouping (Grouping.kt) ----------------------------------------------------------------


def units(s):
    b = s.encode("utf-16-le")
    return [int.from_bytes(b[i:i + 2], "little") for i in range(0, len(b), 2)]


def one(c, f):  # Java's Character.toUpperCase/toLowerCase(char): simple mapping, one unit
    if 0xD800 <= c <= 0xDFFF:
        return c
    if c == 0x130 and f is str.lower:
        return 0x69  # İ: Java's simple mapping is i (Python's full one is i + a dot)
    m = f(chr(c))
    return ord(m) if len(m) == 1 and ord(m) <= 0xFFFF else c


def fold_cmp(a, b):  # String.CASE_INSENSITIVE_ORDER
    x, y = units(a), units(b)
    for c1, c2 in zip(x, y):
        if c1 == c2:
            continue
        c1, c2 = one(c1, str.upper), one(c2, str.upper)
        if c1 == c2:
            continue
        c1, c2 = one(c1, str.lower), one(c2, str.lower)
        if c1 != c2:
            return c1 - c2
    return len(x) - len(y)


def stable_sort(lst, key_cmp):
    import functools
    return sorted(lst, key=functools.cmp_to_key(key_cmp))  # Python's sort is stable


def item(i, name, cat="", nxt=None, sc=None):
    return {"id": i, "name": name, "category": cat, "next": nxt, "score": sc}


ITEMS = [item("a", "walk", "Health", 300, 0.5), item("b", " Read", "health ", None, 0.2),
         item("c", "Émile", "", 100, None), item("d", "éclair", "Work", 100, 0.2),
         item("e", "Zed", "ΟΔΟΣ", None, None), item("f", "apple", "Work", 50, 1.0),
         item("g", "Apple", "οδος", 200, 0.9), item("h", "ß", "İstanbul", None, 0.0)]


def nl(a, b):  # nullsLast ascending
    if a is None and b is None:
        return 0
    if a is None:
        return 1
    if b is None:
        return -1
    return (a > b) - (a < b)


def sort_items(items, how):
    if how == "next":
        return stable_sort(items, lambda p, q: nl(p["next"], q["next"]))
    if how == "attention":
        return stable_sort(items, lambda p, q: nl(p["score"], q["score"]))
    if how == "name":
        return stable_sort(items, lambda p, q: fold_cmp(p["name"].strip(), q["name"].strip()))
    return list(items)


def key(c):
    return c.strip().lower()


def by_category(items, order):
    named, idx, rest = [], {}, []
    for it in items:
        if it["category"].strip() == "":
            rest.append(it)
            continue
        k = key(it["category"])
        if k in idx:
            named[idx[k]][1].append(it)
        else:
            idx[k] = len(named)
            named.append((it["category"].strip(), [it]))
    named = stable_sort(named, lambda p, q: fold_cmp(p[0], q[0]))
    allg = named + ([("Other", rest)] if rest else [])
    if order:
        pos = {k: i for i, k in enumerate(order)}
        allg = sorted(allg, key=lambda g: pos.get(key(g[0]), 2 ** 31 - 1))
    return [{"name": n, "items": [i["id"] for i in its]} for n, its in allg]


def categories(items):
    seen, out = set(), []
    for it in items:
        c = it["category"].strip()
        if c and c.lower() not in seen:
            seen.add(c.lower())
            out.append(c)
    return stable_sort(out, fold_cmp)


def move(lst, frm, to):
    lst = list(lst)
    if not (0 <= frm < len(lst) and 0 <= to < len(lst)):
        return lst
    lst.insert(to, lst.pop(frm))
    return lst


def reorder_within(allv, group, frm, to):
    if not (0 <= frm < len(group) and 0 <= to < len(group)) or frm == to:
        return list(allv)
    moved = move(group, frm, to)
    it = iter(moved)
    return [next(it) if x in group else x for x in allv]


SHOWN = ["Health", "ΟΔΟΣ", "Work", "Other"]
grouping = {
    "items": ITEMS,
    "sorts": [{"how": h, "ids": [i["id"] for i in sort_items(ITEMS, h)]} for h in ("custom", "next", "attention", "name", "nope")],
    "byCategory": [{"order": o, "groups": by_category(ITEMS, o)} for o in ([], ["work", "other"], ["οδος", "health", "health"], ["nope"])],
    "categories": categories(ITEMS),
    "keys": [{"category": c, "key": key(c)} for c in ("Health", " health ", "ΟΔΟΣ", "ΟΔΟΣ ΜΑΣ", "İstanbul", "Σ", "AΣ.", "ὈΔΥΣΣΕΎΣ")],
    "moveGroup": [{"shown": SHOWN, "from": f, "to": t, "keys": [key(x) for x in move(SHOWN, f, t)] if 0 <= f < 4 and 0 <= t < 4 else [key(x) for x in SHOWN]}
                  for f, t in ((0, 2), (3, 0), (1, 1), (5, 0), (0, -1))],
    "reorderWithin": [{"all": list("abcdefgh"), "group": g, "from": f, "to": t, "order": reorder_within(list("abcdefgh"), g, f, t)}
                      for g, f, t in ((["b", "d", "f"], 0, 2), (["b", "d", "f"], 2, 0), (["a", "h"], 0, 1), (["c"], 0, 0), (["b", "d"], 0, 9))],
    "allFolded": [{"groups": g, "folded": f, "all": all(x in f for x in g)} for g, f in
                  ((["health", "work"], ["work", "health", "x"]), (["health", "work"], ["work"]), ([], []), (["a"], []))],
    "compare": [{"a": a, "b": b, "sign": (lambda v: (v > 0) - (v < 0))(fold_cmp(a, b))} for a, b in
                (("apple", "Apple"), ("apple", "banana"), ("Émile", "éclair"), ("ß", "SS"), ("abc", "ab"), ("ΟΔΟΣ", "οδος"), ("Z", "a"), ("_", "a"))],
}

# ---- run detection (RunDetector.kt) --------------------------------------------------------

CFG = {"runCadence": 140, "windowMs": 30000, "startAfterMs": 60000, "endAfterMs": 90000}


def cadence(s, now):
    if not s["samples"]:
        return 0.0
    latest = s["samples"][-1]
    base = next((x for x in reversed(s["samples"]) if x[0] <= now - CFG["windowMs"]), s["samples"][0])
    span = now - base[0]
    if span < CFG["windowMs"] // 2:
        return 0.0
    return (latest[1] - base[1]) * 60000.0 / span


def evaluate(s, now):
    fast = cadence(s, now) >= CFG["runCadence"]
    if not s["running"]:
        if not fast:
            s["fastSince"] = None
            return None
        if s["fastSince"] is None:
            s["fastSince"] = now
        since = s["fastSince"]
        if now - since >= CFG["startAfterMs"]:
            s["running"] = True
            s["runStart"] = since - CFG["windowMs"] // 2
            s["lastFast"] = now
            return {"kind": "started", "at": s["runStart"]}
        return None
    if fast:
        s["lastFast"] = now
        return None
    if now - s["lastFast"] >= CFG["endAfterMs"]:
        s["running"] = False
        s["fastSince"] = None
        return {"kind": "finished", "startedAt": s["runStart"], "endedAt": s["lastFast"]}
    return None


def steps(s, t, total):
    sm = s["samples"]
    if sm and (total < sm[-1][1] or t < sm[-1][0]):
        sm.clear()
    sm.append([t, total])
    while len(sm) > 2 and sm[1][0] < t - 2 * CFG["windowMs"]:
        sm.pop(0)
    return evaluate(s, t)


def script(parts):
    """parts: ("run", seconds, spm) feeds one reading a second; ("tick", seconds) ticks every 15 s;
    ("reset",) restarts the counter's total at 0."""
    inputs, t, total = [], 0, 1000
    for p in parts:
        if p[0] == "run":
            for _ in range(p[1]):
                t += 1000
                total += p[2] / 60.0
                inputs.append({"steps": [t, int(total)]})
        elif p[0] == "tick":
            for _ in range(p[1] // 15):
                t += 15000
                inputs.append({"tick": t})
        elif p[0] == "reset":
            total = 0
    return inputs


SCRIPTS = {
    "a five-minute run": [("run", 300, 165), ("tick", 180)],
    "brisk walking": [("run", 600, 115), ("tick", 60)],
    "a dash for the bus": [("run", 45, 170), ("run", 60, 20), ("tick", 60)],
    "a traffic light": [("run", 120, 165), ("run", 40, 0), ("run", 120, 165), ("tick", 180)],
    "the phone restarts mid-run": [("run", 120, 165), ("reset",), ("run", 120, 165), ("tick", 180)],
    "nothing": [("tick", 120)],
}
runs = []
for name, parts in SCRIPTS.items():
    s = {"samples": [], "running": False, "fastSince": None, "runStart": 0, "lastFast": 0}
    inputs = script(parts)
    events = []
    for i, inp in enumerate(inputs):
        e = steps(s, *inp["steps"]) if "steps" in inp else evaluate(s, inp["tick"])
        if e:
            events.append({"after": i, "event": e})
    runs.append({"about": name, "inputs": inputs, "events": events,
                 "final": json.loads(json.dumps(s)), "cadence": cadence(s, inputs[-1].get("tick", inputs[-1].get("steps", [0])[0]))})

out = {"about": __doc__.strip().split("\n")[0], "config": CFG, "rng": rng, "problems": problems,
       "stats": stats, "grouping": grouping, "runs": runs}
with open("numbers.json", "w") as f:
    json.dump(out, f, indent=1, ensure_ascii=False)
    f.write("\n")
print({k: len(v) if isinstance(v, (list, dict)) else 1 for k, v in out.items()},
      [(r["about"], [e["event"]["kind"] for e in r["events"]]) for r in runs])

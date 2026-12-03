#!/usr/bin/env python3
"""Writes time.json: the shared test file for zones, repeat rules, alarm plans and triggers.

The expected answers come from Python's zoneinfo (the system's zone database) and a plain
model of the Kotlin core's rules (android/core Repeat.kt, AlarmPlan.kt, Trigger.kt). The Go
core, the Kotlin core (which also checks every zone case against java.time) and the emulator
all check the file. Run it from this folder: python3 make_time.py
"""
import datetime as dt
import json
import math
from zoneinfo import ZoneInfo

UTC = dt.timezone.utc
START = dt.datetime(2025, 12, 31, tzinfo=UTC)   # the zones' window
END = dt.datetime(2028, 1, 2, tzinfo=UTC)
ZONES = ["America/New_York", "Europe/London", "Australia/Sydney", "Australia/Lord_Howe",
         "Asia/Kolkata", "America/St_Johns"]


def offset(z, t):  # seconds east of UTC at t (seconds since 1970)
    return int(dt.datetime.fromtimestamp(t, z).utcoffset().total_seconds())


def context(name):
    z = ZoneInfo(name)
    s, e = int(START.timestamp()), int(END.timestamp())
    trans, prev, t = [], offset(z, s), s
    while t < e:
        n = min(t + 3600, e)
        if offset(z, n) != prev:
            lo, hi = t, n  # the change is in (lo, hi]
            while hi - lo > 1:
                mid = (lo + hi) // 2
                if offset(z, mid) == prev:
                    lo = mid
                else:
                    hi = mid
            prev = offset(z, hi)
            trans.append({"at": hi * 1000, "offset": prev})
        t = n
    return {"zone": name, "offset": offset(z, s), "transitions": trans}


def resolve(name, y, mo, d, h, mi):  # java.time's rule: gap -> forward, overlap -> first
    return int(dt.datetime(y, mo, d, h, mi, tzinfo=ZoneInfo(name), fold=0).timestamp()) * 1000


def local(name, ms):
    x = dt.datetime.fromtimestamp(ms / 1000, ZoneInfo(name))
    return x.date().isoformat(), x.hour, x.minute


contexts = {n: context(n) for n in ZONES}
resolves, offsets, locals_ = [], [], []
for n in ZONES:
    z = ZoneInfo(n)
    for tr in contexts[n]["transitions"]:
        t = tr["at"] // 1000
        for ms in (tr["at"] - 1, tr["at"], tr["at"] + 1):
            offsets.append({"zone": n, "at": ms, "offset": offset(z, ms // 1000)})
            locals_.append({"zone": n, "at": ms, "local": list(local(n, ms))})
        before = offset(z, t - 1)
        wall = dt.datetime.fromtimestamp(t + before, UTC)  # the wall clock just before the change
        for minutes in (-31, -1, 0, 1, 15, 29, 30, 31, 59, 60, 61):
            w = wall + dt.timedelta(minutes=minutes)
            resolves.append({"zone": n, "date": w.date().isoformat(), "hour": w.hour, "minute": w.minute,
                             "at": resolve(n, w.year, w.month, w.day, w.hour, w.minute)})
    for (y, mo, d, h, mi) in ((2026, 6, 15, 9, 0), (2027, 1, 1, 0, 0), (2026, 12, 31, 23, 59)):
        resolves.append({"zone": n, "date": f"{y:04d}-{mo:02d}-{d:02d}", "hour": h, "minute": mi,
                         "at": resolve(n, y, mo, d, h, mi)})

# ---- repeat rules (Repeat.kt) -------------------------------------------------------------


def norm(r):  # Repeat.fromJson
    if not isinstance(r, dict):
        return {"kind": "daily"}
    raw = r.get("days") if isinstance(r.get("days"), list) else []
    def opt_int(x):  # org.json's optInt: numbers cut to whole ones, numeric text read, else 0
        if isinstance(x, bool):
            return 0
        if isinstance(x, (int, float)):
            return int(x)
        try:
            return int(float(x.strip()))
        except Exception:
            return 0
    ds = set(opt_int(x) for x in raw)
    k = r.get("kind")
    if k == "weekly":
        w = {x for x in ds if 1 <= x <= 7}
        return {"kind": "weekly", "days": w} if 0 < len(w) < 7 else {"kind": "daily"}
    if k == "monthly":
        m = {x for x in ds if 1 <= x <= 31 or x == -1}
        return {"kind": "monthly", "days": m} if m else {"kind": "daily"}
    if k == "once":
        try:
            return {"kind": "once", "date": dt.date.fromisoformat(r.get("date"))}
        except Exception:
            return {"kind": "daily"}
    return {"kind": "daily"}


def matches(r, date):
    r = norm(r)
    k = r["kind"]
    if k == "weekly":
        return date.isoweekday() in r["days"]
    if k == "monthly":
        last = (date.replace(day=28) + dt.timedelta(days=4)).replace(day=1) - dt.timedelta(days=1)
        return date.day in r["days"] or (-1 in r["days"] and date.day == last.day)
    if k == "once":
        return date == r["date"]
    return True


RULES = [None, {"kind": "daily"}, {"kind": "weekly", "days": [1, 2, 3, 4, 5]}, {"kind": "weekly", "days": [6, 7]},
         {"kind": "weekly", "days": []}, {"kind": "weekly", "days": [1, 2, 3, 4, 5, 6, 7]},
         {"kind": "weekly", "days": [3, 9, 0]}, {"kind": "monthly", "days": [31]},
         {"kind": "monthly", "days": [-1]}, {"kind": "monthly", "days": [1, 15, 31]},
         {"kind": "monthly", "days": [29]}, {"kind": "once", "date": "2026-03-08"},
         {"kind": "once", "date": "nope"}, {"kind": "once", "date": 5}, {"kind": "yearly", "days": [1]},
         {"kind": "weekly", "days": [2.9, "3", True]}, {"kind": "weekly", "days": "1,2", "date": 3}]
DATES = ["2026-02-28", "2026-03-01", "2026-03-08", "2026-04-30", "2026-05-31", "2028-02-28", "2028-02-29",
         "2026-12-31", "2026-03-09", "2026-03-11"]
repeat = [{"rule": r, "date": d, "matches": matches(r, dt.date.fromisoformat(d))} for r in RULES for d in DATES]

# ---- alarm plans (AlarmPlan.kt) ------------------------------------------------------------


def about(date, hour, yesterday):  # Days.forAlarm
    d = date - dt.timedelta(days=1) if hour < 4 else date
    return d - dt.timedelta(days=1) if yesterday else d


def occurrences(name, plan, now_ms, count):
    if not plan["times"]:
        return []
    z = ZoneInfo(name)
    date = dt.datetime.fromtimestamp(now_ms / 1000, z).date()
    last = date + dt.timedelta(days=400)
    out = []
    while len(out) < count and date <= last:
        for i, t in enumerate(plan["times"]):
            rule = t["days"] if t.get("days") is not None else plan.get("repeat")
            if not matches(rule, date):
                continue
            at = resolve(name, date.year, date.month, date.day, t["hour"], t["minute"])
            if at > now_ms:
                ld, lh, _ = local(name, at)
                out.append({"time": i, "at": at,
                            "day": about(dt.date.fromisoformat(ld), lh, plan.get("aboutYesterday", False)).isoformat()})
        date += dt.timedelta(days=1)
    out.sort(key=lambda o: o["at"])
    return out[:count]


def ms(name, y, mo, d, h, mi):
    return resolve(name, y, mo, d, h, mi)


NY = "America/New_York"
PLANS = [
    ("daily 7:00", {"times": [{"hour": 7, "minute": 0}], "repeat": {"kind": "daily"}}, ms(NY, 2026, 3, 6, 12, 0), 5),
    ("2:30 across spring forward", {"times": [{"hour": 2, "minute": 30}]}, ms(NY, 2026, 3, 6, 12, 0), 4),
    ("1:30 across fall back", {"times": [{"hour": 1, "minute": 30}]}, ms(NY, 2026, 10, 30, 12, 0), 4),
    ("1:30 asked during the repeated hour", {"times": [{"hour": 1, "minute": 30}]}, ms(NY, 2026, 11, 1, 1, 15) + 3600000, 2),
    ("3:30 about yesterday", {"times": [{"hour": 3, "minute": 30}], "aboutYesterday": True}, ms(NY, 2026, 3, 6, 12, 0), 4),
    ("two times, weekdays", {"times": [{"hour": 21, "minute": 0}, {"hour": 6, "minute": 45}],
                             "repeat": {"kind": "weekly", "days": [1, 2, 3, 4, 5]}}, ms(NY, 2026, 3, 6, 20, 0), 6),
    ("per-time days", {"times": [{"hour": 8, "minute": 0, "days": {"kind": "weekly", "days": [6, 7]}},
                                 {"hour": 7, "minute": 0}], "repeat": {"kind": "weekly", "days": [1]}},
     ms(NY, 2026, 3, 1, 0, 0), 6),
    ("monthly 31st and last day", {"times": [{"hour": 9, "minute": 0}], "repeat": {"kind": "monthly", "days": [31, -1]}},
     ms(NY, 2026, 1, 15, 0, 0), 6),
    ("monthly 29th over a long gap", {"times": [{"hour": 9, "minute": 0}], "repeat": {"kind": "monthly", "days": [29]}},
     ms(NY, 2027, 1, 30, 0, 0), 2),
    ("once, passed", {"times": [{"hour": 9, "minute": 0}], "repeat": {"kind": "once", "date": "2026-03-08"}},
     ms(NY, 2026, 3, 9, 0, 0), 3),
    ("once, ahead", {"times": [{"hour": 9, "minute": 0}], "repeat": {"kind": "once", "date": "2026-03-08"}},
     ms(NY, 2026, 3, 1, 0, 0), 3),
    ("no times", {"times": []}, ms(NY, 2026, 3, 1, 0, 0), 3),
    ("exactly now isn't next", {"times": [{"hour": 7, "minute": 0}]}, ms(NY, 2026, 3, 6, 7, 0), 1),
]
plans = [{"about": a, "zone": NY, "plan": p, "now": n, "count": c, "occurrences": occurrences(NY, p, n, c)}
         for a, p, n, c in PLANS]
LH = "Australia/Lord_Howe"
lhtr = contexts[LH]["transitions"][0]["at"]
plans.append({"about": "Lord Howe's half-hour change", "zone": LH, "plan": {"times": [{"hour": 2, "minute": 15}]},
              "now": lhtr - 86400000, "count": 3,
              "occurrences": occurrences(LH, {"times": [{"hour": 2, "minute": 15}]}, lhtr - 86400000, 3)})


def next_trigger(name, h, mi, now_ms):
    z = ZoneInfo(name)
    date = dt.datetime.fromtimestamp(now_ms / 1000, z).date()
    for i in range(4):
        d = date + dt.timedelta(days=i)
        at = resolve(name, d.year, d.month, d.day, h, mi)
        if at > now_ms or i == 3:
            return at


nexts = [{"zone": NY, "hour": h, "minute": mi, "now": n, "at": next_trigger(NY, h, mi, n)} for h, mi, n in [
    (7, 0, ms(NY, 2026, 11, 7, 6, 59)), (7, 0, ms(NY, 2026, 11, 7, 7, 0)), (7, 0, ms(NY, 2026, 11, 7, 22, 0)),
    (7, 0, ms(NY, 2026, 3, 7, 23, 0)), (7, 0, ms(NY, 2026, 10, 31, 23, 0)), (2, 30, ms(NY, 2026, 3, 8, 0, 0)),
    (1, 30, ms(NY, 2026, 11, 1, 0, 0)), (1, 30, ms(NY, 2026, 11, 1, 1, 15) + 3600000)]]


def nearest(times, h, mi):
    m = h * 60 + mi
    best, bd = -1, 0
    for i, t in enumerate(times):
        d = abs(t["hour"] * 60 + t["minute"] - m)
        d = min(d, 1440 - d)
        if best < 0 or d < bd:
            best, bd = i, d
    return best


TIMES = [{"hour": 7, "minute": 0}, {"hour": 12, "minute": 0}, {"hour": 23, "minute": 30}]
nearestv = [{"times": TIMES, "hour": h, "minute": mi, "nearest": nearest(TIMES, h, mi)}
            for h, mi in [(6, 0), (9, 29), (9, 30), (9, 31), (0, 10), (18, 0), (17, 45), (3, 15)]]
nearestv.append({"times": [], "hour": 5, "minute": 0, "nearest": -1})
nearestv.append({"times": [{"hour": 6, "minute": 0}, {"hour": 6, "minute": 0}], "hour": 6, "minute": 1, "nearest": 0})

# ---- triggers (Trigger.kt) -----------------------------------------------------------------


def distance(lat1, lon1, lat2, lon2):
    r = 6371000.0
    dlat, dlon = math.radians(lat2 - lat1), math.radians(lon2 - lon1)
    a = math.sin(dlat / 2) ** 2 + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlon / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


HOME = {"name": "Home", "lat": 40.7128, "lon": -74.006, "radiusM": 200}
TRIGGERS = {
    "arrive": {"kind": "arrive", "place": HOME, "oncePerDay": True, "days": {"kind": "weekly", "days": [1, 2, 3, 4, 5]}},
    "leave window": {"kind": "leave", "place": HOME, "oncePerDay": False, "windowStart": "06:00", "windowEnd": "09:00"},
    "arrive night window": {"kind": "arrive", "place": HOME, "windowStart": "22:00", "windowEnd": "02:00"},
    "arrive no place": {"kind": "arrive"},
    "run start": {"kind": "run-start"},
    "run end 20": {"kind": "run-end", "minRunMinutes": 20, "oncePerDay": False},
    "run for 30": {"kind": "run-for", "minRunMinutes": 30},
    "run for 0": {"kind": "run-for", "minRunMinutes": 0},
    "odd fields": {"kind": 5, "where": "upstairs", "oncePerDay": "false", "minRunMinutes": "45.9",
                   "windowStart": "7:5", "windowEnd": "25:00", "place": {"lat": "91", "lon": 0}},
    "time at home": {"kind": "time", "where": "at", "place": HOME},
}


def clock(s):
    if not isinstance(s, str):
        return None
    p = s.split(":")
    try:
        h, m = int(p[0]), int(p[1])
    except Exception:
        return None
    return (h, m) if 0 <= h <= 23 and 0 <= m <= 59 else None


def parse_trigger(o):  # Trigger.fromJson
    kind = o.get("kind") if o.get("kind") in ("time", "arrive", "leave", "run-start", "run-end", "run-for") else "time"
    p = o.get("place")
    place = None
    if isinstance(p, dict) and "lat" in p and "lon" in p:
        lat, lon = float(p["lat"]), float(p["lon"])
        if -90 <= lat <= 90 and -180 <= lon <= 180:
            place = {"name": p.get("name", "Place"), "lat": lat, "lon": lon,
                     "radiusM": min(max(int(float(p.get("radiusM", 200))), 50), 5000)}
    once = o.get("oncePerDay", True)
    if isinstance(once, str):
        once = {"true": True, "false": False}.get(once.lower(), True)
    mrm = o.get("minRunMinutes", 0)
    mrm = min(max(int(float(mrm)), 0), 600)
    where = o.get("where") if o.get("where") in ("anywhere", "at", "away") else "anywhere"
    return {"kind": kind, "place": place, "where": where, "ws": clock(o.get("windowStart")),
            "we": clock(o.get("windowEnd")), "once": once, "mrm": mrm, "days": o.get("days")}


def in_window(t, h, mi):
    if t["ws"] is None or t["we"] is None:
        return True
    n, s, e = h * 60 + mi, t["ws"][0] * 60 + t["ws"][1], t["we"][0] * 60 + t["we"][1]
    return s <= n <= e if s <= e else n >= s or n <= e


def conditions(t, date, h, mi, rang):
    return matches(t["days"], date) and in_window(t, h, mi) and not (t["once"] and rang)


MOMENTS = [("2026-03-09", 7, 30), ("2026-03-08", 7, 30), ("2026-03-09", 23, 0), ("2026-03-09", 1, 59),
           ("2026-03-09", 2, 1), ("2026-03-09", 9, 0), ("2026-03-09", 9, 1)]
events = []
for name, o in TRIGGERS.items():
    t = parse_trigger(o)
    for d, h, mi in MOMENTS:
        date = dt.date.fromisoformat(d)
        for rang in (False, True):
            c = conditions(t, date, h, mi, rang)
            is_place = t["kind"] in ("arrive", "leave")
            row = {"trigger": name, "date": d, "hour": h, "minute": mi, "rangToday": rang,
                   "inWindow": in_window(t, h, mi), "conditions": c,
                   "arrive": is_place and t["place"] is not None and t["kind"] == "arrive" and c,
                   "leave": is_place and t["place"] is not None and t["kind"] == "leave" and c,
                   "runStart": t["kind"] == "run-start" and c,
                   "runEnd15": t["kind"] == "run-end" and 15 >= t["mrm"] and c,
                   "runEnd25": t["kind"] == "run-end" and 25 >= t["mrm"] and c,
                   "runFor10": t["kind"] == "run-for" and 10 >= max(t["mrm"], 1) and c,
                   "runFor30": t["kind"] == "run-for" and 30 >= max(t["mrm"], 1) and c}
            events.append(row)

parsed = {}
for name, o in TRIGGERS.items():
    t = parse_trigger(o)
    parsed[name] = {"kind": t["kind"], "where": t["where"], "oncePerDay": t["once"], "minRunMinutes": t["mrm"],
                    "windowStart": None if t["ws"] is None else "%02d:%02d" % t["ws"],
                    "windowEnd": None if t["we"] is None else "%02d:%02d" % t["we"],
                    "place": t["place"]}

location = []
for where in ("anywhere", "at", "away"):
    for dist in (None, 0.0, 199.9, 200.0, 200.1, 5000.0):
        for place in (HOME, None):
            if place is None or where == "anywhere" or dist is None:
                allows = True
            else:
                inside = dist <= place["radiusM"]
                allows = inside if where == "at" else not inside
            location.append({"where": where, "place": place, "distanceM": dist, "allows": allows})

distances = [{"from": a, "to": b, "distanceM": distance(*a, *b)} for a, b in [
    ((40.7128, -74.006), (40.7128, -74.006)), ((40.7128, -74.006), (40.7138, -74.006)),
    ((40.7128, -74.006), (51.5074, -0.1278)), ((-33.8688, 151.2093), (35.6762, 139.6503)),
    ((0, 179.9), (0, -179.9)), ((89.9, 0), (-89.9, 180))]]

coordinates = []
for text, want in [("40.7128, -74.0060", (40.7128, -74.006)), ("(40.7128,-74.0060)", (40.7128, -74.006)),
                   ("40.7128 -74.0060", (40.7128, -74.006)), (" 40.7128;\t-74.0060 ", (40.7128, -74.006)),
                   ("+40.5, .5", (40.5, 0.5)), ("4e1, 1.5d", (40.0, 1.5)), ("91, 0", None), ("0, 181", None),
                   ("40.7", None), ("1, 2, 3", None), ("north, south", None), ("", None), ("NaN, 0", None),
                   ("40.7128,\u000b-74.006", (40.7128, -74.006)), ("1.5., 2", None), ("-, 2", None)]:
    coordinates.append({"text": text, "coordinates": list(want) if want else None})

out = {
    "about": "Zones, repeat rules, alarm plans and triggers (android/core Repeat.kt, AlarmPlan.kt, Trigger.kt; "
             "shared/core zone, plan, trigger). Written by make_time.py from Python's zoneinfo (tzdata) and a model of "
             "the Kotlin rules: a local time in a gap moves forward by the gap, one that happens twice is its first.",
    "zones": contexts, "offsets": offsets, "locals": locals_, "resolve": resolves,
    "repeat": repeat, "plans": plans, "nextTrigger": nexts, "nearestTime": nearestv,
    "triggers": TRIGGERS, "parsedTriggers": parsed, "events": events, "location": location,
    "distance": distances, "coordinates": coordinates,
}


def plain(o):  # sets and dates to JSON
    if isinstance(o, dict):
        return {k: plain(v) for k, v in o.items()}
    if isinstance(o, (list, tuple)):
        return [plain(v) for v in o]
    return o


with open("time.json", "w") as f:
    json.dump(plain(out), f, indent=1, ensure_ascii=False)
    f.write("\n")
print({k: len(v) if isinstance(v, (list, dict)) else 1 for k, v in out.items()})

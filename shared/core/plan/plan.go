package plan

import (
	"encoding/json"
	"sort"

	"gist.dev/core/days"
	"gist.dev/core/zone"
)

// Time is a time of day a check-in rings, with its own days (nil: the check-in's repeat).
type Time struct {
	Hour, Minute int
	Days         *Repeat
}

// Plan is what of a check-in decides when it rings.
type Plan struct {
	Times          []Time
	Repeat         Repeat
	AboutYesterday bool
}

// DaysFor is the rule time t follows.
func (p Plan) DaysFor(t Time) Repeat {
	if t.Days != nil {
		return *t.Days
	}
	return p.Repeat
}

type planJSON struct {
	Times []struct {
		Hour   int             `json:"hour"`
		Minute int             `json:"minute"`
		Days   json.RawMessage `json:"days"`
	} `json:"times"`
	Repeat         json.RawMessage `json:"repeat"`
	AboutYesterday bool            `json:"aboutYesterday"`
}

// ParsePlan reads {"times": [{"hour", "minute", "days" (a repeat, or null)}], "repeat",
// "aboutYesterday"}.
func ParsePlan(raw []byte) (Plan, error) {
	var j planJSON
	if err := json.Unmarshal(raw, &j); err != nil {
		return Plan{}, err
	}
	p := Plan{Repeat: ParseRepeat(j.Repeat), AboutYesterday: j.AboutYesterday}
	for _, t := range j.Times {
		x := Time{Hour: t.Hour, Minute: t.Minute}
		if len(t.Days) > 0 && string(t.Days) != "null" {
			r := ParseRepeat(t.Days)
			x.Days = &r
		}
		p.Times = append(p.Times, x)
	}
	return p, nil
}

// Occurrence is one upcoming ring: which of the plan's times, when (ms), and the day its
// answers count for.
type Occurrence struct {
	Time int       // index into Plan.Times
	At   int64     // ms since 1970
	Day  days.Date // the day it's about
}

// LookAhead is how far ahead Occurrences looks: enough for any monthly date.
const LookAhead = 400

// Occurrences is the plan's next count rings, soonest first, all strictly after now (ms).
func Occurrences(p Plan, now int64, z zone.Zone, count int) []Occurrence {
	var out []Occurrence
	if len(p.Times) == 0 {
		return out // only event triggers: no set times
	}
	date, _, _ := z.Local(now)
	last := date.Add(LookAhead)
	for len(out) < count && !last.Before(date) {
		for i, t := range p.Times {
			if !p.DaysFor(t).Matches(date) {
				continue
			}
			at := z.Resolve(date, t.Hour, t.Minute)
			if at > now {
				d, h, _ := z.Local(at)
				day, _ := days.ForAlarm(d, h, p.AboutYesterday)
				out = append(out, Occurrence{i, at, day})
			}
		}
		date = date.Add(1)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].At < out[j].At })
	if len(out) > count {
		out = out[:count]
	}
	return out
}

// NextTrigger is the next time (ms) strictly after now that it's hour:minute locally.
func NextTrigger(hour, minute int, now int64, z zone.Zone) int64 {
	date, _, _ := z.Local(now)
	for i := 0; i < 3; i++ {
		if at := z.Resolve(date.Add(i), hour, minute); at > now {
			return at
		}
	}
	return z.Resolve(date.Add(3), hour, minute)
}

// NearestTime is the index of the time closest to hour:minute (either way, around midnight
// too; the first of equals), or -1 when there are none.
func NearestTime(times []Time, hour, minute int) int {
	m := hour*60 + minute
	best, bestD := -1, 0
	for i, t := range times {
		d := t.Hour*60 + t.Minute - m
		if d < 0 {
			d = -d
		}
		d = min(d, 24*60-d)
		if best < 0 || d < bestD {
			best, bestD = i, d
		}
	}
	return best
}

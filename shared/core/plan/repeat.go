// Package plan is when check-ins ring (android/core Repeat.kt, AlarmPlan.kt): the days a
// repeat rule allows, and a check-in's next rings at its times, in the phone's time zone.
package plan

import (
	"encoding/json"
	"math"
	"strconv"
	"strings"

	"gist.dev/core/days"
)

// Repeat kinds.
const (
	Daily   = "daily"
	Weekly  = "weekly"
	Monthly = "monthly"
	Once    = "once"
)

// LastDay in a monthly rule's days is the month's last day, however long it is.
const LastDay = -1

// Repeat is which dates something rings on: every day; on Days of the week (1 Monday … 7
// Sunday); on Days of the month (1…31, or LastDay; a date the month doesn't have is skipped
// that month); or Once, on Date.
type Repeat struct {
	Kind string
	Days map[int]bool
	Date days.Date
}

// EveryDay is the rule nothing else says.
var EveryDay = Repeat{Kind: Daily}

// Matches reports whether the rule rings on d.
func (r Repeat) Matches(d days.Date) bool {
	switch r.Kind {
	case Weekly:
		return r.Days[d.Weekday()]
	case Monthly:
		return r.Days[d.Day()] || (r.Days[LastDay] && d.Day() == d.MonthLength())
	case Once:
		return d == r.Date
	}
	return true
}

// ParseRepeat reads a rule as the apps store it ({"kind", "days", "date"}); anything missing
// or unreadable is every day, as the Kotlin core reads it.
func ParseRepeat(raw []byte) Repeat {
	f := Fields(raw)
	if f == nil {
		return EveryDay
	}
	set := map[int]bool{}
	var list []json.RawMessage
	if json.Unmarshal(f["days"], &list) == nil {
		for _, d := range list {
			set[optInt(d)] = true
		}
	}
	keep := func(ok func(int) bool) map[int]bool {
		out := map[int]bool{}
		for d := range set {
			if ok(d) {
				out[d] = true
			}
		}
		return out
	}
	switch OptString(f["kind"], "") {
	case Weekly:
		w := keep(func(d int) bool { return d >= 1 && d <= 7 })
		if len(w) == 0 || len(w) == 7 {
			return EveryDay
		}
		return Repeat{Kind: Weekly, Days: w}
	case Monthly:
		m := keep(func(d int) bool { return d >= 1 && d <= 31 || d == LastDay })
		if len(m) == 0 {
			return EveryDay
		}
		return Repeat{Kind: Monthly, Days: m}
	case Once:
		d, err := days.Parse(OptString(f["date"], ""))
		if err != nil {
			return EveryDay
		}
		return Repeat{Kind: Once, Date: d}
	}
	return EveryDay
}

// optInt: a JSON number (or text holding one) cut to a whole one, 0 for anything else
// (org.json's optInt on a list).
func optInt(m json.RawMessage) int {
	if f, ok := OptDouble(m); ok {
		return JavaInt(f)
	}
	return 0
}

// JavaInt is f as Java's (int) cast makes it: toward zero, NaN as 0, and held to 32 bits.
func JavaInt(f float64) int {
	switch {
	case math.IsNaN(f):
		return 0
	case f >= math.MaxInt32:
		return math.MaxInt32
	case f <= math.MinInt32:
		return math.MinInt32
	}
	return int(f)
}

// Fields is a JSON object's fields, or nil when it isn't an object. The apps' stored JSON is
// read field by field, so one field of the wrong type doesn't spoil the others (as org.json's
// opt… calls read it).
func Fields(raw []byte) map[string]json.RawMessage {
	var f map[string]json.RawMessage
	if len(raw) == 0 || json.Unmarshal(raw, &f) != nil {
		return nil
	}
	return f
}

// OptString is a JSON string's text, or def for anything else.
func OptString(m json.RawMessage, def string) string {
	var s string
	if m == nil || json.Unmarshal(m, &s) != nil {
		return def
	}
	return s
}

// OptBool is a JSON true/false (or the text "true"/"false" in any case), or def.
func OptBool(m json.RawMessage, def bool) bool {
	var b bool
	if m != nil && json.Unmarshal(m, &b) == nil {
		return b
	}
	switch strings.ToLower(OptString(m, "")) {
	case "true":
		return true
	case "false":
		return false
	}
	return def
}

// OptDouble is a JSON number, or a string holding one.
func OptDouble(m json.RawMessage) (float64, bool) {
	var f float64
	if m != nil && json.Unmarshal(m, &f) == nil {
		return f, true
	}
	if s := OptString(m, ""); s != "" {
		if f, err := strconv.ParseFloat(strings.TrimSpace(s), 64); err == nil {
			return f, true
		}
	}
	return 0, false
}

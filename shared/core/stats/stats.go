// Package stats is how on track a check-in has been (android/core Stats.kt, Score.kt): each
// question's mark for a day, the days that count, the score over the last days, and how long
// check-ins take. The words and colours for these stay in the apps.
package stats

import (
	"sort"
	"strings"

	"gist.dev/core/links"
)

// Result statuses (one time's result on one day).
const (
	Rang      = "rang"
	Answered  = "answered"
	Done      = "done"
	Skipped   = "skipped"
	Dismissed = "dismissed"
)

// Question types.
const (
	YesNo  = "yesNo"
	Number = "number"
	Text   = "text"
)

// Marks for a question on a day.
const (
	OnTrack  = "ON_TRACK"
	OffTrack = "OFF_TRACK"
	Skip     = "SKIPPED"
	None     = "NONE"
)

// DefaultDays is how many days a score looks back.
const DefaultDays = 7

// Question is what of a question decides its marks.
type Question struct {
	ID        string `json:"id"`
	YesIsGood bool   `json:"yesIsGood"`
	Type      string `json:"type"`
}

// Took is how long a check-in took (seconds): getting started (nil: it was early) and doing it.
type Took struct {
	Start *int `json:"start"`
	Steps int  `json:"steps"`
}

// Result is one time's result on one day.
type Result struct {
	Status  string            `json:"status"`
	Answers map[string]bool   `json:"answers"`
	Values  map[string]string `json:"values"`
	Took    *Took             `json:"took"`
}

// Day is a day's results, by time.
type Day map[string]Result

// TakesValue: answered by typing rather than yes or no.
func (q Question) TakesValue() bool { return q.Type != YesNo }

// OnTrack: was r on track for the question? known is false when r says nothing about it.
func (q Question) OnTrack(r Result) (onTrack, known bool) {
	if q.TakesValue() {
		if v, ok := r.Values[q.ID]; ok {
			return strings.TrimFunc(v, links.IsKotlinSpace) != "", true // "": asked and left empty
		}
	}
	if a, ok := r.Answers[q.ID]; ok {
		return a == q.YesIsGood, true // yes/no, or answered back when it was yes/no
	}
	return false, false
}

// DayMark is how the question went on the day, across all its times: off track if any time
// was off track or rang and was never finished; on track if every time that rang was; skipped
// if every time was skipped; none if nothing rang.
func DayMark(q Question, day Day) string {
	var counted []Result
	skipped := false
	for _, r := range day {
		if r.Status == Skipped {
			skipped = true
			continue
		}
		if r.Status == Rang {
			return OffTrack // missed
		}
		counted = append(counted, r)
	}
	marked := false
	for _, r := range counted {
		if ok, known := q.OnTrack(r); known {
			if !ok {
				return OffTrack
			}
			marked = true
		}
	}
	switch {
	case marked:
		return OnTrack
	case skipped:
		return Skip
	}
	return None
}

// Logged is the days among days (in their order) when the check-in rang or was answered:
// skipped-only days don't count.
func Logged(results map[string]Day, days []string) []string {
	var out []string
	for _, d := range days {
		day, ok := results[d]
		if !ok {
			continue
		}
		for _, r := range day {
			if r.Status != Skipped {
				out = append(out, d)
				break
			}
		}
	}
	return out
}

// DayOnTrack: a logged day is fully on track if no question was off track (or missed).
func DayOnTrack(questions []Question, day Day) bool {
	for _, r := range day {
		if r.Status == Rang {
			return false
		}
	}
	for _, q := range questions {
		if DayMark(q, day) == OffTrack {
			return false
		}
	}
	return true
}

// Score is the share of the logged days among days that were fully on track; ok is false
// when none were logged.
func Score(questions []Question, results map[string]Day, days []string) (score float64, ok bool) {
	logged := Logged(results, days)
	if len(logged) == 0 {
		return 0, false
	}
	n := 0
	for _, d := range logged {
		if DayOnTrack(questions, results[d]) {
			n++
		}
	}
	return float64(n) / float64(len(logged)), true
}

// Average is the average of the known scores (nil ones are unknown); ok is false when none are.
func Average(scores []*float64) (avg float64, ok bool) {
	sum, n := 0.0, 0
	for _, s := range scores {
		if s != nil {
			sum += *s
			n++
		}
	}
	if n == 0 {
		return 0, false
	}
	return sum / float64(n), true
}

// TimingDay is a day's average timing (seconds); Start is nil when every timed check-in that
// day was early.
type TimingDay struct {
	Day   string `json:"day"`
	Start *int   `json:"start"`
	Steps int    `json:"steps"`
}

// Timing is the days among days (in their order) that have timings, with each day's averages
// (whole seconds, rounded down).
func Timing(results map[string]Day, days []string) []TimingDay {
	var out []TimingDay
	for _, d := range days {
		n, steps, starts, startSum := 0, 0, 0, 0
		for _, r := range results[d] {
			if r.Took == nil {
				continue
			}
			n++
			steps += r.Took.Steps
			if r.Took.Start != nil {
				starts++
				startSum += *r.Took.Start
			}
		}
		if n == 0 {
			continue
		}
		td := TimingDay{Day: d, Steps: steps / n}
		if starts > 0 {
			avg := startSum / starts
			td.Start = &avg
		}
		out = append(out, td)
	}
	return out
}

// Median is the middle value (the lower-rounded mean of the two middle ones for an even
// count); ok is false with none.
func Median(values []int) (median int, ok bool) {
	if len(values) == 0 {
		return 0, false
	}
	s := append([]int{}, values...)
	sort.Ints(s)
	if len(s)%2 == 1 {
		return s[len(s)/2], true
	}
	return (s[len(s)/2-1] + s[len(s)/2]) / 2, true
}

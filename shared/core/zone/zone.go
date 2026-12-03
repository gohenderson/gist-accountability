// Package zone is local time in a time zone, worked out from the offsets the phone gives
// (CONTRACT.md, Time). The phone's own zone database is the authority: Go's would be older than
// Android's on Android, and missing on the iPhone. So a Zone is the offsets in force over a
// window of time, and everything here is arithmetic on them.
//
// A local time that doesn't exist (a spring-forward gap) means the same wall time moved forward
// by the gap; one that happens twice (fall-back) means its first occurrence. This is java.time's
// rule (ZonedDateTime.of), stated here so nothing depends on Go's time.Date, which doesn't
// promise a choice.
package zone

import (
	"errors"
	"sort"

	"gist.dev/core/days"
)

// Transition: from At (ms since 1970) the offset is Offset seconds east of UTC.
type Transition struct {
	At     int64 `json:"at"`
	Offset int   `json:"offset"`
}

// Zone is a zone's offsets over a window: Offset before the first transition, then each
// transition in order.
type Zone struct {
	ID          string       `json:"zone"`
	Offset      int          `json:"offset"`
	Transitions []Transition `json:"transitions"`
}

// Check returns an error when the transitions aren't in order.
func (z Zone) Check() error {
	if !sort.SliceIsSorted(z.Transitions, func(i, j int) bool { return z.Transitions[i].At < z.Transitions[j].At }) {
		return errors.New("transitions out of order")
	}
	return nil
}

// OffsetAt is the offset (seconds) in force at instant ms.
func (z Zone) OffsetAt(ms int64) int {
	i := sort.Search(len(z.Transitions), func(i int) bool { return z.Transitions[i].At > ms })
	if i == 0 {
		return z.Offset
	}
	return z.Transitions[i-1].Offset
}

// floorDiv is a/b rounded down (ms before 1970 are negative).
func floorDiv(a, b int64) int64 {
	q := a / b
	if (a%b != 0) && ((a < 0) != (b < 0)) {
		q--
	}
	return q
}

// Local is the local date, hour and minute at instant ms.
func (z Zone) Local(ms int64) (date days.Date, hour, minute int) {
	s := floorDiv(ms, 1000) + int64(z.OffsetAt(ms))
	date = days.FromUnix(s)
	secs := s - date.Unix()
	return date, int(secs / 3600), int(secs % 3600 / 60)
}

// Resolve is the instant (ms) of local time hour:minute on date, by the rule above.
func (z Zone) Resolve(date days.Date, hour, minute int) int64 {
	local := date.Unix() + int64(hour*3600+minute*60) // local time, read as if it were UTC
	offsets := map[int]bool{z.Offset: true}
	for _, t := range z.Transitions {
		offsets[t.Offset] = true
	}
	best, found := int64(0), false
	for o := range offsets {
		ms := (local - int64(o)) * 1000
		if z.OffsetAt(ms) == o && (!found || ms < best) {
			best, found = ms, true
		}
	}
	if found {
		return best // the only one, or the first of two
	}
	// In a gap: the offset before it, which lands the same distance past the gap.
	prev := z.Offset
	for _, t := range z.Transitions {
		if t.At/1000+int64(prev) <= local && local < t.At/1000+int64(t.Offset) {
			return (local - int64(prev)) * 1000
		}
		prev = t.Offset
	}
	return (local - int64(z.Offset)) * 1000 // can't happen with a consistent zone
}

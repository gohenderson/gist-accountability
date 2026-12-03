// Package days is Gist's calendar days: which day an alarm is about (days roll over at 4 AM)
// and runs of days. A Date has no time or zone: callers pass the phone's local date.
package days

import (
	"fmt"
	"time"
)

// Rollover is the hour days roll over at: an alarm ringing before it is about the day before.
const Rollover = 4

const layout = "2006-01-02"

// Date is a calendar day.
type Date struct {
	t time.Time // midnight UTC
}

// Of is the day year-month-day (out-of-range parts roll over, as time.Date does).
func Of(year int, month time.Month, day int) Date {
	return Date{time.Date(year, month, day, 0, 0, 0, 0, time.UTC)}
}

// Parse reads "2026-12-02".
func Parse(s string) (Date, error) {
	t, err := time.Parse(layout, s)
	if err != nil {
		return Date{}, fmt.Errorf("not a day: %q", s)
	}
	return Date{t}, nil
}

// String is "2026-12-02".
func (d Date) String() string { return d.t.Format(layout) }

// Add is the day n days later (earlier when n is negative).
func (d Date) Add(n int) Date { return Date{d.t.AddDate(0, 0, n)} }

// ForAlarm is the day a check-in ringing at hour (0–23) on date is about: the day before when
// it rings before Rollover, and one more day back when it's about yesterday.
func ForAlarm(date Date, hour int, aboutYesterday bool) (Date, error) {
	if hour < 0 || hour > 23 {
		return Date{}, fmt.Errorf("not an hour: %d", hour)
	}
	if hour < Rollover {
		date = date.Add(-1)
	}
	if aboutYesterday {
		date = date.Add(-1)
	}
	return date, nil
}

// Last is the n days up to today, most recent first.
func Last(n int, today Date) ([]Date, error) {
	if n < 0 {
		return nil, fmt.Errorf("not a count: %d", n)
	}
	out := make([]Date, n)
	for i := range out {
		out[i] = today.Add(-i)
	}
	return out, nil
}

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

// Year, Month and Day are the date's parts.
func (d Date) Year() int         { return d.t.Year() }
func (d Date) Month() time.Month { return d.t.Month() }
func (d Date) Day() int          { return d.t.Day() }

// Weekday is 1 (Monday) to 7 (Sunday).
func (d Date) Weekday() int {
	w := int(d.t.Weekday())
	if w == 0 {
		return 7
	}
	return w
}

// MonthLength is how many days the date's month has.
func (d Date) MonthLength() int {
	return time.Date(d.t.Year(), d.t.Month()+1, 0, 0, 0, 0, 0, time.UTC).Day()
}

// Before reports whether d is earlier than e.
func (d Date) Before(e Date) bool { return d.t.Before(e.t) }

// Unix is midnight of the date as seconds since 1970 in UTC: what "local time as if it were
// UTC" arithmetic needs (package zone).
func (d Date) Unix() int64 { return d.t.Unix() }

// FromUnix is the date of t seconds since 1970, read in UTC.
func FromUnix(t int64) Date {
	u := time.Unix(t, 0).UTC()
	return Of(u.Year(), u.Month(), u.Day())
}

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

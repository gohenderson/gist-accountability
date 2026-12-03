package gistcore

import (
	"fmt"
	"time"
)

// rolloverHour: an alarm that rings before 4 AM is about the previous day.
const rolloverHour = 4

const dayLayout = "2006-01-02"

func parseDay(day string) (time.Time, error) {
	t, err := time.Parse(dayLayout, day)
	if err != nil {
		return t, fmt.Errorf("not a day: %q", day)
	}
	return t, nil
}

// DayForAlarm is the day ("2026-12-02") a check-in ringing at hour on date is about: the day
// before when it rings before 4 AM, and one more day back when it's about yesterday. date and
// hour are the phone's local time.
func DayForAlarm(date string, hour int, aboutYesterday bool) (day string, err error) {
	defer guard(&err)
	t, err := parseDay(date)
	if err != nil {
		return "", err
	}
	if hour < 0 || hour > 23 {
		return "", fmt.Errorf("not an hour: %d", hour)
	}
	if hour < rolloverHour {
		t = t.AddDate(0, 0, -1)
	}
	if aboutYesterday {
		t = t.AddDate(0, 0, -1)
	}
	return t.Format(dayLayout), nil
}

// LastDays is the n days up to today, most recent first, as a JSON list.
func LastDays(n int, today string) (days string, err error) {
	defer guard(&err)
	t, err := parseDay(today)
	if err != nil {
		return "", err
	}
	if n < 0 {
		return "", fmt.Errorf("not a count: %d", n)
	}
	out := make([]string, n)
	for i := range out {
		out[i] = t.AddDate(0, 0, -i).Format(dayLayout)
	}
	return toJSON(out)
}

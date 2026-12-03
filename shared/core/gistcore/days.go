package gistcore

import "gist.dev/core/days"

// DayForAlarm is the day ("2026-12-02") a check-in ringing at hour on date is about (see
// days.ForAlarm). date and hour are the phone's local time.
func DayForAlarm(date string, hour int, aboutYesterday bool) (day string, err error) {
	defer guard(&err)
	d, err := days.Parse(date)
	if err != nil {
		return "", err
	}
	d, err = days.ForAlarm(d, hour, aboutYesterday)
	if err != nil {
		return "", err
	}
	return d.String(), nil
}

// LastDays is the n days up to today, most recent first, as a JSON list.
func LastDays(n int, today string) (list string, err error) {
	defer guard(&err)
	d, err := days.Parse(today)
	if err != nil {
		return "", err
	}
	all, err := days.Last(n, d)
	if err != nil {
		return "", err
	}
	out := make([]string, len(all))
	for i, x := range all {
		out[i] = x.String()
	}
	return toJSON(out)
}

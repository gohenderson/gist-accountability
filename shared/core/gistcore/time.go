package gistcore

import (
	"encoding/json"
	"errors"

	"gist.dev/core/days"
	"gist.dev/core/plan"
	"gist.dev/core/trigger"
	"gist.dev/core/zone"
)

// Zones, repeat rules, alarm plans and triggers (packages zone, plan, trigger). A zone crosses
// as JSON {"zone", "offset", "transitions": [{"at", "offset"}]}: the phone's own offsets over
// the window the call needs (CONTRACT.md, Time).

func parseZone(s string) (zone.Zone, error) {
	var z zone.Zone
	if err := json.Unmarshal([]byte(s), &z); err != nil {
		return z, errors.New("invalid: not a zone")
	}
	if err := z.Check(); err != nil {
		return z, errors.New("invalid: " + err.Error())
	}
	return z, nil
}

func parseDay(s string) (days.Date, error) {
	d, err := days.Parse(s)
	if err != nil {
		return d, errors.New("invalid: " + err.Error())
	}
	return d, nil
}

// ZoneOffset is the offset (seconds east of UTC) in force at ms.
func ZoneOffset(zoneJSON string, ms int64) (offset int, err error) {
	defer guard(&err)
	z, err := parseZone(zoneJSON)
	if err != nil {
		return 0, err
	}
	return z.OffsetAt(ms), nil
}

// ZoneResolve is the instant (ms) of local time hour:minute on date (a gap moves forward by
// the gap; a repeated time is its first occurrence).
func ZoneResolve(zoneJSON, date string, hour, minute int) (ms int64, err error) {
	defer guard(&err)
	z, err := parseZone(zoneJSON)
	if err != nil {
		return 0, err
	}
	d, err := parseDay(date)
	if err != nil {
		return 0, err
	}
	return z.Resolve(d, hour, minute), nil
}

// RepeatMatches reports whether a repeat rule (as the apps store it) rings on date.
func RepeatMatches(repeat, date string) (matches bool, err error) {
	defer guard(&err)
	d, err := parseDay(date)
	if err != nil {
		return false, err
	}
	return plan.ParseRepeat([]byte(repeat)).Matches(d), nil
}

type occurrenceJSON struct {
	Time int    `json:"time"`
	At   int64  `json:"at"`
	Day  string `json:"day"`
}

// Occurrences is a plan's next count rings after now (ms), soonest first, as JSON [{"time"
// (index into the plan's times), "at" (ms), "day"}]. The plan is JSON {"times": [{"hour",
// "minute", "days"}], "repeat", "aboutYesterday"}.
func Occurrences(planJSON string, now int64, zoneJSON string, count int) (list string, err error) {
	defer guard(&err)
	p, err := plan.ParsePlan([]byte(planJSON))
	if err != nil {
		return "", errors.New("invalid: not a plan")
	}
	z, err := parseZone(zoneJSON)
	if err != nil {
		return "", err
	}
	out := []occurrenceJSON{}
	for _, o := range plan.Occurrences(p, now, z, count) {
		out = append(out, occurrenceJSON{o.Time, o.At, o.Day.String()})
	}
	return toJSON(out)
}

// NextTrigger is the next time (ms) strictly after now that it's hour:minute locally.
func NextTrigger(hour, minute int, now int64, zoneJSON string) (ms int64, err error) {
	defer guard(&err)
	z, err := parseZone(zoneJSON)
	if err != nil {
		return 0, err
	}
	return plan.NextTrigger(hour, minute, now, z), nil
}

// NearestTime is the index of the time (JSON [{"hour", "minute"}]) closest to hour:minute, or
// -1 when there are none.
func NearestTime(times string, hour, minute int) (index int, err error) {
	defer guard(&err)
	var t []plan.Time
	if err := json.Unmarshal([]byte(times), &t); err != nil {
		return 0, errors.New("invalid: not a list of times")
	}
	return plan.NearestTime(t, hour, minute), nil
}

// TriggerInWindow reports whether hour:minute is inside a trigger's time window.
func TriggerInWindow(triggerJSON string, hour, minute int) (in bool, err error) {
	defer guard(&err)
	return trigger.Parse([]byte(triggerJSON)).InWindow(hour, minute), nil
}

// TriggerConditions reports whether a trigger's days, window and once-a-day hold at local
// date, hour:minute.
func TriggerConditions(triggerJSON, date string, hour, minute int, rangToday bool) (hold bool, err error) {
	defer guard(&err)
	d, err := parseDay(date)
	if err != nil {
		return false, err
	}
	return trigger.Parse([]byte(triggerJSON)).ConditionsHold(d, hour, minute, rangToday), nil
}

// PlaceEventRings: should entering (or leaving) a trigger's place ring the check-in now?
func PlaceEventRings(enabled bool, triggerJSON string, entering bool, date string, hour, minute int, rangToday bool) (rings bool, err error) {
	defer guard(&err)
	d, err := parseDay(date)
	if err != nil {
		return false, err
	}
	return trigger.Parse([]byte(triggerJSON)).PlaceEventRings(enabled, entering, d, hour, minute, rangToday), nil
}

// RunEventRings: should a run that just started (finished < 0) or just finished after finished
// minutes ring the check-in?
func RunEventRings(enabled bool, triggerJSON string, finished int, date string, hour, minute int, rangToday bool) (rings bool, err error) {
	defer guard(&err)
	d, err := parseDay(date)
	if err != nil {
		return false, err
	}
	return trigger.Parse([]byte(triggerJSON)).RunEventRings(enabled, finished, d, hour, minute, rangToday), nil
}

// RunProgressRings: should the check-in ring now that the run has lasted minutes?
func RunProgressRings(enabled bool, triggerJSON string, minutes int, date string, hour, minute int, rangToday bool) (rings bool, err error) {
	defer guard(&err)
	d, err := parseDay(date)
	if err != nil {
		return false, err
	}
	return trigger.Parse([]byte(triggerJSON)).RunProgressRings(enabled, minutes, d, hour, minute, rangToday), nil
}

// LocationAllows: ring a timed check-in with a place condition (where; the place as JSON, or ""
// for none) given you're distanceM from it? known is false when the location isn't known.
func LocationAllows(where, placeJSON string, distanceM float64, known bool) (allows bool, err error) {
	defer guard(&err)
	var p *trigger.Place
	if pl, ok := trigger.ParsePlace([]byte(placeJSON)); ok {
		p = &pl
	}
	return trigger.LocationAllows(where, p, distanceM, known), nil
}

// DistanceM is the great-circle distance in metres.
func DistanceM(lat1, lon1, lat2, lon2 float64) float64 {
	return trigger.DistanceM(lat1, lon1, lat2, lon2)
}

// ParseCoordinates reads "40.7128, -74.0060" as JSON [lat, lon], or "" when it isn't a place.
func ParseCoordinates(text string) (coordinates string, err error) {
	defer guard(&err)
	lat, lon, ok := trigger.ParseCoordinates(text)
	if !ok {
		return "", nil
	}
	return toJSON([2]float64{lat, lon})
}

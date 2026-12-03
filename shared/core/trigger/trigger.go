// Package trigger is what makes a check-in ring besides its times, and the conditions that
// must hold (android/core Trigger.kt): arriving at or leaving a place, starting, finishing or
// being some minutes into a run, the days and time window, at most once a day, and for timed
// rings, being at or away from a place. Location and steps are read on the phone.
package trigger

import (
	"math"
	"regexp"
	"strconv"
	"strings"

	"gist.dev/core/days"
	"gist.dev/core/links"
	"gist.dev/core/plan"
)

// Kinds.
const (
	Time     = "time"
	Arrive   = "arrive"
	Leave    = "leave"
	RunStart = "run-start"
	RunEnd   = "run-end"
	RunFor   = "run-for"
)

// Where a timed ring may happen.
const (
	Anywhere = "anywhere"
	At       = "at"
	Away     = "away"
)

// DefaultRadius is a place's radius in metres when none is given.
const DefaultRadius = 200

var kinds = map[string]bool{Time: true, Arrive: true, Leave: true, RunStart: true, RunEnd: true, RunFor: true}

// Place is a circle of RadiusM metres around Lat, Lon.
type Place struct {
	Name     string
	Lat, Lon float64
	RadiusM  int
}

// Clock is a time of day.
type Clock struct{ Hour, Minute int }

// Trigger is one way a check-in rings and its conditions.
type Trigger struct {
	Kind          string
	Place         *Place
	Where         string // Time only
	WindowStart   *Clock // event kinds only
	WindowEnd     *Clock
	OncePerDay    bool
	MinRunMinutes int // RunEnd: the shortest run that counts; RunFor: how far in
	Days          plan.Repeat
}

// IsPlace: arriving or leaving.
func (t Trigger) IsPlace() bool { return t.Kind == Arrive || t.Kind == Leave }

// ValidCoordinates: a latitude and longitude on Earth.
func ValidCoordinates(lat, lon float64) bool {
	return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
}

// DistanceM is the great-circle distance in metres.
func DistanceM(lat1, lon1, lat2, lon2 float64) float64 {
	const r = 6_371_000.0
	rad := func(d float64) float64 { return d / 180 * math.Pi }
	dLat := rad(lat2 - lat1)
	dLon := rad(lon2 - lon1)
	a := math.Pow(math.Sin(dLat/2), 2) + math.Cos(rad(lat1))*math.Cos(rad(lat2))*math.Pow(math.Sin(dLon/2), 2)
	return 2 * r * math.Asin(math.Sqrt(a))
}

// Contains reports whether lat, lon is inside the place.
func (p Place) Contains(lat, lon float64) bool {
	return DistanceM(p.Lat, p.Lon, lat, lon) <= float64(p.RadiusM)
}

// separators: Java's \s is ASCII white space, vertical tab included.
var separators = regexp.MustCompile(`[,; \t\n\x0B\f\r]+`)

// ParseCoordinates reads "40.7128, -74.0060" (as copied from a maps app); ok is false when it
// isn't a place on Earth.
func ParseCoordinates(text string) (lat, lon float64, ok bool) {
	t := strings.TrimFunc(text, links.IsKotlinSpace)
	t = strings.TrimSuffix(strings.TrimPrefix(t, "("), ")")
	var parts []string
	for _, p := range separators.Split(t, -1) {
		if p != "" {
			parts = append(parts, p)
		}
	}
	if len(parts) != 2 {
		return 0, 0, false
	}
	lat, ok1 := parseNumber(parts[0])
	lon, ok2 := parseNumber(parts[1])
	if !ok1 || !ok2 || !ValidCoordinates(lat, lon) {
		return 0, 0, false
	}
	return lat, lon, true
}

// parseNumber reads a decimal number as Java's parseDouble does for what a person would type:
// an optional sign, digits with an optional point and exponent, and an optional d or f.
var number = regexp.MustCompile(`^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?[dDfF]?$`)

func parseNumber(s string) (float64, bool) {
	if !number.MatchString(s) {
		return 0, false
	}
	f, err := strconv.ParseFloat(strings.TrimRight(s, "dDfF"), 64)
	return f, err == nil
}

// InWindow reports whether hour:minute is inside the trigger's window (none: any time). A
// window like 22:00–02:00 crosses midnight.
func (t Trigger) InWindow(hour, minute int) bool {
	if t.WindowStart == nil || t.WindowEnd == nil {
		return true
	}
	n := hour*60 + minute
	s := t.WindowStart.Hour*60 + t.WindowStart.Minute
	e := t.WindowEnd.Hour*60 + t.WindowEnd.Minute
	if s <= e {
		return n >= s && n <= e
	}
	return n >= s || n <= e
}

// ConditionsHold: the days, the time window and once a day, shared by all event triggers.
// rangToday: it already rang (or was answered) today.
func (t Trigger) ConditionsHold(date days.Date, hour, minute int, rangToday bool) bool {
	return t.Days.Matches(date) && t.InWindow(hour, minute) && !(t.OncePerDay && rangToday)
}

// PlaceEventRings: should entering (or leaving) the place ring an enabled check-in now?
func (t Trigger) PlaceEventRings(enabled, entering bool, date days.Date, hour, minute int, rangToday bool) bool {
	if !enabled || !t.IsPlace() || t.Place == nil || (t.Kind == Arrive) != entering {
		return false
	}
	return t.ConditionsHold(date, hour, minute, rangToday)
}

// RunEventRings: should a run that just started (finished < 0) or just finished after finished
// minutes ring an enabled check-in?
func (t Trigger) RunEventRings(enabled bool, finished int, date days.Date, hour, minute int, rangToday bool) bool {
	if !enabled {
		return false
	}
	switch t.Kind {
	case RunStart:
		if finished >= 0 {
			return false
		}
	case RunEnd:
		if finished < 0 || finished < t.MinRunMinutes {
			return false
		}
	default:
		return false
	}
	return t.ConditionsHold(date, hour, minute, rangToday)
}

// RunProgressRings: should an enabled check-in ring now that the run has lasted minutes?
func (t Trigger) RunProgressRings(enabled bool, minutes int, date days.Date, hour, minute int, rangToday bool) bool {
	if !enabled || t.Kind != RunFor || minutes < max(t.MinRunMinutes, 1) {
		return false
	}
	return t.ConditionsHold(date, hour, minute, rangToday)
}

// LocationAllows: for a timed ring with a place condition, ring given you're distanceM from the
// place? Unknown location (known false) rings anyway: better a ring too many than a missed one.
func LocationAllows(where string, place *Place, distanceM float64, known bool) bool {
	if place == nil || where == Anywhere || !known {
		return true
	}
	inside := distanceM <= float64(place.RadiusM)
	if where == At {
		return inside
	}
	return !inside
}

// ParsePlace reads a place as the apps store it ({"name", "lat", "lon", "radiusM"}); ok is
// false without a valid latitude and longitude.
func ParsePlace(raw []byte) (p Place, ok bool) {
	f := plan.Fields(raw)
	if f == nil || f["lat"] == nil || f["lon"] == nil {
		return Place{}, false
	}
	lat, ok1 := plan.OptDouble(f["lat"])
	lon, ok2 := plan.OptDouble(f["lon"])
	if !ok1 || !ok2 || !ValidCoordinates(lat, lon) {
		return Place{}, false
	}
	p = Place{Name: plan.OptString(f["name"], "Place"), Lat: lat, Lon: lon, RadiusM: DefaultRadius}
	if r, ok := plan.OptDouble(f["radiusM"]); ok {
		p.RadiusM = plan.JavaInt(r)
	}
	p.RadiusM = min(max(p.RadiusM, 50), 5000)
	return p, true
}

// Parse reads a trigger as the apps store it; anything missing or unreadable takes its
// default, field by field, as the Kotlin core reads it.
func Parse(raw []byte) Trigger {
	f := plan.Fields(raw)
	t := Trigger{Kind: Time, Where: Anywhere, OncePerDay: true, Days: plan.EveryDay}
	if f == nil {
		return t
	}
	if k := plan.OptString(f["kind"], Time); kinds[k] {
		t.Kind = k
	}
	if p, ok := ParsePlace(f["place"]); ok {
		t.Place = &p
	}
	if w := plan.OptString(f["where"], Anywhere); w == Anywhere || w == At || w == Away {
		t.Where = w
	}
	t.WindowStart = ParseClock(plan.OptString(f["windowStart"], ""))
	t.WindowEnd = ParseClock(plan.OptString(f["windowEnd"], ""))
	t.OncePerDay = plan.OptBool(f["oncePerDay"], true)
	if m, ok := plan.OptDouble(f["minRunMinutes"]); ok {
		t.MinRunMinutes = min(max(plan.JavaInt(m), 0), 600)
	}
	t.Days = plan.ParseRepeat(f["days"])
	return t
}

// ParseClock reads "07:30" (hours 0–23, minutes 0–59), or nil.
func ParseClock(s string) *Clock {
	parts := strings.Split(s, ":")
	if len(parts) < 2 {
		return nil
	}
	h, err1 := strconv.Atoi(parts[0])
	m, err2 := strconv.Atoi(parts[1])
	if err1 != nil || err2 != nil || h < 0 || h > 23 || m < 0 || m > 59 {
		return nil
	}
	return &Clock{h, m}
}

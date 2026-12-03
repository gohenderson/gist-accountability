package trigger

import (
	"encoding/json"
	"math"
	"os"
	"testing"

	"gist.dev/core/days"
)

type file struct {
	Triggers       map[string]json.RawMessage
	ParsedTriggers map[string]struct {
		Kind, Where            string
		OncePerDay             bool
		MinRunMinutes          int
		WindowStart, WindowEnd *string
		Place                  *struct {
			Name     string
			Lat, Lon float64
			RadiusM  int
		}
	}
	Events []struct {
		Trigger                                       string
		Date                                          string
		Hour, Minute                                  int
		RangToday                                     bool
		InWindow, Conditions, Arrive, Leave, RunStart bool
		RunEnd15, RunEnd25, RunFor10, RunFor30        bool
	}
	Location []struct {
		Where     string
		Place     json.RawMessage
		DistanceM *float64
		Allows    bool
	}
	Distance []struct {
		From, To  [2]float64
		DistanceM float64
	}
	Coordinates []struct {
		Text        string
		Coordinates *[2]float64
	}
}

func load(t *testing.T) file {
	t.Helper()
	b, err := os.ReadFile("../vectors/time.json")
	if err != nil {
		t.Fatal(err)
	}
	var f file
	if err := json.Unmarshal(b, &f); err != nil {
		t.Fatal(err)
	}
	if len(f.Events) == 0 || len(f.Location) == 0 || len(f.Coordinates) == 0 {
		t.Fatal("no vectors")
	}
	return f
}

func clockText(c *Clock) *string {
	if c == nil {
		return nil
	}
	s := string([]byte{byte('0' + c.Hour/10), byte('0' + c.Hour%10), ':', byte('0' + c.Minute/10), byte('0' + c.Minute%10)})
	return &s
}

func same(a, b *string) bool { return (a == nil) == (b == nil) && (a == nil || *a == *b) }

func TestParseVectors(t *testing.T) {
	f := load(t)
	for name, w := range f.ParsedTriggers {
		got := Parse(f.Triggers[name])
		if got.Kind != w.Kind || got.Where != w.Where || got.OncePerDay != w.OncePerDay || got.MinRunMinutes != w.MinRunMinutes ||
			!same(clockText(got.WindowStart), w.WindowStart) || !same(clockText(got.WindowEnd), w.WindowEnd) {
			t.Errorf("%s: %+v, want %+v", name, got, w)
		}
		if (got.Place == nil) != (w.Place == nil) || (got.Place != nil && (got.Place.Name != w.Place.Name ||
			got.Place.Lat != w.Place.Lat || got.Place.Lon != w.Place.Lon || got.Place.RadiusM != w.Place.RadiusM)) {
			t.Errorf("%s place: %+v, want %+v", name, got.Place, w.Place)
		}
	}
}

func TestEventVectors(t *testing.T) {
	f := load(t)
	for _, c := range f.Events {
		tr := Parse(f.Triggers[c.Trigger])
		d, _ := days.Parse(c.Date)
		h, m, r := c.Hour, c.Minute, c.RangToday
		check := func(what string, got, want bool) {
			if got != want {
				t.Errorf("%s %s %s %02d:%02d rang=%v: %v, want %v", c.Trigger, what, c.Date, h, m, r, got, want)
			}
		}
		check("inWindow", tr.InWindow(h, m), c.InWindow)
		check("conditions", tr.ConditionsHold(d, h, m, r), c.Conditions)
		check("arrive", tr.PlaceEventRings(true, true, d, h, m, r), c.Arrive)
		check("leave", tr.PlaceEventRings(true, false, d, h, m, r), c.Leave)
		check("runStart", tr.RunEventRings(true, -1, d, h, m, r), c.RunStart)
		check("runEnd15", tr.RunEventRings(true, 15, d, h, m, r), c.RunEnd15)
		check("runEnd25", tr.RunEventRings(true, 25, d, h, m, r), c.RunEnd25)
		check("runFor10", tr.RunProgressRings(true, 10, d, h, m, r), c.RunFor10)
		check("runFor30", tr.RunProgressRings(true, 30, d, h, m, r), c.RunFor30)
		if tr.PlaceEventRings(false, true, d, h, m, r) || tr.RunEventRings(false, -1, d, h, m, r) || tr.RunProgressRings(false, 30, d, h, m, r) {
			t.Errorf("%s rang while off", c.Trigger)
		}
	}
}

func TestLocationAndDistance(t *testing.T) {
	f := load(t)
	for _, c := range f.Location {
		var p *Place
		if pl, ok := ParsePlace(c.Place); ok {
			p = &pl
		}
		dist, known := 0.0, c.DistanceM != nil
		if known {
			dist = *c.DistanceM
		}
		if got := LocationAllows(c.Where, p, dist, known); got != c.Allows {
			t.Errorf("LocationAllows(%s, %v, %v) = %v", c.Where, p, c.DistanceM, got)
		}
	}
	for _, c := range f.Distance {
		got := DistanceM(c.From[0], c.From[1], c.To[0], c.To[1])
		if math.Abs(got-c.DistanceM) > 1e-6*math.Max(1, c.DistanceM) {
			t.Errorf("DistanceM(%v, %v) = %v, want %v", c.From, c.To, got, c.DistanceM)
		}
	}
	for _, c := range f.Coordinates {
		lat, lon, ok := ParseCoordinates(c.Text)
		if c.Coordinates == nil {
			if ok {
				t.Errorf("ParseCoordinates(%q) = %v, %v; want none", c.Text, lat, lon)
			}
		} else if !ok || lat != c.Coordinates[0] || lon != c.Coordinates[1] {
			t.Errorf("ParseCoordinates(%q) = %v, %v, %v", c.Text, lat, lon, ok)
		}
	}
	home := Place{"Home", 40.7128, -74.006, 200}
	if !home.Contains(40.7129, -74.006) || home.Contains(40.72, -74.006) {
		t.Error("Contains")
	}
}

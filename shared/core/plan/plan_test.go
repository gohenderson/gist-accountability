package plan

import (
	"encoding/json"
	"os"
	"testing"

	"gist.dev/core/days"
	"gist.dev/core/zone"
)

type file struct {
	Zones  map[string]zone.Zone
	Repeat []struct {
		Rule    json.RawMessage
		Date    string
		Matches bool
	}
	Plans []struct {
		About       string
		Zone        string
		Plan        json.RawMessage
		Now         int64
		Count       int
		Occurrences []struct {
			Time int
			At   int64
			Day  string
		}
	}
	NextTrigger []struct {
		Zone         string
		Hour, Minute int
		Now, At      int64
	}
	NearestTime []struct {
		Times        []Time
		Hour, Minute int
		Nearest      int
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
	if len(f.Repeat) == 0 || len(f.Plans) == 0 || len(f.NextTrigger) == 0 || len(f.NearestTime) == 0 {
		t.Fatal("no vectors")
	}
	return f
}

func TestRepeatVectors(t *testing.T) {
	for _, c := range load(t).Repeat {
		d, _ := days.Parse(c.Date)
		if got := ParseRepeat(c.Rule).Matches(d); got != c.Matches {
			t.Errorf("%s on %s = %v, want %v", c.Rule, c.Date, got, c.Matches)
		}
	}
}

func TestPlanVectors(t *testing.T) {
	f := load(t)
	for _, c := range f.Plans {
		p, err := ParsePlan(c.Plan)
		if err != nil {
			t.Fatal(err)
		}
		got := Occurrences(p, c.Now, f.Zones[c.Zone], c.Count)
		if len(got) != len(c.Occurrences) {
			t.Errorf("%s: %d rings, want %d: %+v", c.About, len(got), len(c.Occurrences), got)
			continue
		}
		for i, o := range got {
			w := c.Occurrences[i]
			if o.Time != w.Time || o.At != w.At || o.Day.String() != w.Day {
				t.Errorf("%s [%d] = %d %d %s, want %+v", c.About, i, o.Time, o.At, o.Day, w)
			}
		}
	}
	for _, c := range f.NextTrigger {
		if got := NextTrigger(c.Hour, c.Minute, c.Now, f.Zones[c.Zone]); got != c.At {
			t.Errorf("NextTrigger(%d:%02d, %d) = %d, want %d", c.Hour, c.Minute, c.Now, got, c.At)
		}
	}
	for _, c := range f.NearestTime {
		if got := NearestTime(c.Times, c.Hour, c.Minute); got != c.Nearest {
			t.Errorf("NearestTime(%v, %d:%02d) = %d, want %d", c.Times, c.Hour, c.Minute, got, c.Nearest)
		}
	}
}

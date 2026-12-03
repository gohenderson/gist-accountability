package zone

import (
	"encoding/json"
	"os"
	"testing"

	"gist.dev/core/days"
)

type file struct {
	Zones   map[string]Zone
	Offsets []struct {
		Zone   string
		At     int64
		Offset int
	}
	Locals []struct {
		Zone  string
		At    int64
		Local [3]any
	}
	Resolve []struct {
		Zone         string
		Date         string
		Hour, Minute int
		At           int64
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
	if len(f.Zones) == 0 || len(f.Resolve) == 0 || len(f.Offsets) == 0 {
		t.Fatal("no vectors")
	}
	return f
}

func TestZoneVectors(t *testing.T) {
	f := load(t)
	for name, z := range f.Zones {
		if err := z.Check(); err != nil || z.ID != name {
			t.Errorf("%s: %v", name, err)
		}
	}
	for _, c := range f.Offsets {
		if got := f.Zones[c.Zone].OffsetAt(c.At); got != c.Offset {
			t.Errorf("%s OffsetAt(%d) = %d, want %d", c.Zone, c.At, got, c.Offset)
		}
	}
	for _, c := range f.Locals {
		d, h, m := f.Zones[c.Zone].Local(c.At)
		if d.String() != c.Local[0] || float64(h) != c.Local[1] || float64(m) != c.Local[2] {
			t.Errorf("%s Local(%d) = %s %d:%d, want %v", c.Zone, c.At, d, h, m, c.Local)
		}
	}
	for _, c := range f.Resolve {
		d, _ := days.Parse(c.Date)
		if got := f.Zones[c.Zone].Resolve(d, c.Hour, c.Minute); got != c.At {
			t.Errorf("%s Resolve(%s %02d:%02d) = %d, want %d (off by %d min)", c.Zone, c.Date, c.Hour, c.Minute, got, c.At, (got-c.At)/60000)
		}
	}
}

func TestNoTransitions(t *testing.T) {
	z := Zone{ID: "Asia/Kolkata", Offset: 19800}
	at := z.Resolve(days.Of(2026, 1, 1), 0, 0)
	if at != (days.Of(2026, 1, 1).Unix()-19800)*1000 {
		t.Error("fixed offset")
	}
	if d, h, m := z.Local(at); d != days.Of(2026, 1, 1) || h != 0 || m != 0 {
		t.Error("local")
	}
	if d, h, _ := z.Local(-1); d != days.Of(1970, 1, 1) || h != 5 {
		t.Errorf("before 1970: %s %d", d, h)
	}
	if (Zone{Transitions: []Transition{{2, 0}, {1, 0}}}).Check() == nil {
		t.Error("out of order transitions were accepted")
	}
}

package rundetect

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

func TestVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/numbers.json")
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		Config Config
		Runs   []struct {
			About  string
			Inputs []struct {
				Steps *[2]int64
				Tick  *int64
			}
			Events []struct {
				After int
				Event Event
			}
			Final   State
			Cadence float64
		}
	}
	if err := json.Unmarshal(b, &f); err != nil || len(f.Runs) == 0 {
		t.Fatal("no vectors", err)
	}
	if f.Config != Default {
		t.Errorf("config %+v, want %+v", f.Config, Default)
	}
	for _, r := range f.Runs {
		s := State{}
		var got []Event
		var at []int
		last := int64(0)
		for i, in := range r.Inputs {
			var e *Event
			if in.Steps != nil {
				s, e = Steps(Default, s, in.Steps[0], in.Steps[1])
				last = in.Steps[0]
			} else {
				s, e = Tick(Default, s, *in.Tick)
				last = *in.Tick
			}
			if e != nil {
				got, at = append(got, *e), append(at, i)
			}
		}
		if len(got) != len(r.Events) {
			t.Errorf("%s: events %+v, want %+v", r.About, got, r.Events)
			continue
		}
		for i := range got {
			if got[i] != r.Events[i].Event || at[i] != r.Events[i].After {
				t.Errorf("%s: event %d = %+v after %d, want %+v", r.About, i, got[i], at[i], r.Events[i])
			}
		}
		if len(s.Samples) == 0 {
			s.Samples = []Sample{}
		}
		if len(r.Final.Samples) == 0 {
			r.Final.Samples = []Sample{}
		}
		if !reflect.DeepEqual(s, r.Final) {
			t.Errorf("%s: final state %+v, want %+v", r.About, s, r.Final)
		}
		if c := Cadence(Default, s, last); c != r.Cadence {
			t.Errorf("%s: cadence %v, want %v", r.About, c, r.Cadence)
		}
	}
}

func TestStateIsAValue(t *testing.T) {
	s, _ := Steps(Default, State{}, 1000, 10)
	s2, _ := Steps(Default, s, 2000, 12)
	if len(s.Samples) != 1 || len(s2.Samples) != 2 {
		t.Error("a step changed the state it was given")
	}
}

package stats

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
		Stats struct {
			Questions []Question
			Results   map[string]Day
			Days      []string
			Marks     []struct{ Question, Day, Mark string }
			OnTrack   []struct {
				Day     string
				OnTrack bool
			}
			Logged []string
			Scores []struct {
				Days      []string
				Questions *[]Question
				Score     *float64
			}
			Timing  []TimingDay
			Medians []struct {
				Values []int
				Median *int
			}
			Averages []struct {
				Scores  []*float64
				Average *float64
			}
		}
	}
	if err := json.Unmarshal(b, &f); err != nil {
		t.Fatal(err)
	}
	v := f.Stats
	if len(v.Marks) == 0 || len(v.Scores) == 0 || len(v.Timing) == 0 {
		t.Fatal("no vectors")
	}
	qs := map[string]Question{}
	for _, q := range v.Questions {
		qs[q.ID] = q
	}
	for _, c := range v.Marks {
		if got := DayMark(qs[c.Question], v.Results[c.Day]); got != c.Mark {
			t.Errorf("DayMark(%s, %s) = %s, want %s", c.Question, c.Day, got, c.Mark)
		}
	}
	for _, c := range v.OnTrack {
		if got := DayOnTrack(v.Questions, v.Results[c.Day]); got != c.OnTrack {
			t.Errorf("DayOnTrack(%s) = %v", c.Day, got)
		}
	}
	if got := Logged(v.Results, v.Days); !reflect.DeepEqual(got, v.Logged) {
		t.Errorf("Logged = %v, want %v", got, v.Logged)
	}
	for _, c := range v.Scores {
		q := v.Questions
		if c.Questions != nil {
			q = *c.Questions
		}
		s, ok := Score(q, v.Results, c.Days)
		if ok != (c.Score != nil) || (ok && s != *c.Score) {
			t.Errorf("Score(%v) = %v %v, want %v", c.Days, s, ok, c.Score)
		}
	}
	if got := Timing(v.Results, v.Days); !reflect.DeepEqual(got, v.Timing) {
		t.Errorf("Timing = %+v, want %+v", got, v.Timing)
	}
	for _, c := range v.Medians {
		m, ok := Median(c.Values)
		if ok != (c.Median != nil) || (ok && m != *c.Median) {
			t.Errorf("Median(%v) = %d %v", c.Values, m, ok)
		}
	}
	for _, c := range v.Averages {
		a, ok := Average(c.Scores)
		if ok != (c.Average != nil) || (ok && a != *c.Average) {
			t.Errorf("Average = %v %v, want %v", a, ok, c.Average)
		}
	}
}

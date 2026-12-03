package gistcore

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

func vectors(t *testing.T, name string, v any) {
	t.Helper()
	b, err := os.ReadFile("../vectors/" + name)
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(b, v); err != nil {
		t.Fatal(err)
	}
}

func TestDaysVectors(t *testing.T) {
	var v struct {
		ForAlarm []struct {
			Date           string
			Hour           int
			AboutYesterday bool
			Day            string
		}
		Last []struct {
			Today string
			N     int
			Days  []string
		}
	}
	vectors(t, "days.json", &v)
	if len(v.ForAlarm) == 0 || len(v.Last) == 0 {
		t.Fatal("no vectors")
	}
	for _, c := range v.ForAlarm {
		got, err := DayForAlarm(c.Date, c.Hour, c.AboutYesterday)
		if err != nil || got != c.Day {
			t.Errorf("DayForAlarm(%s, %d, %v) = %q, %v; want %q", c.Date, c.Hour, c.AboutYesterday, got, err, c.Day)
		}
	}
	for _, c := range v.Last {
		s, err := LastDays(c.N, c.Today)
		var got []string
		if err == nil {
			err = json.Unmarshal([]byte(s), &got)
		}
		if err != nil || !reflect.DeepEqual(got, c.Days) {
			t.Errorf("LastDays(%d, %s) = %v, %v; want %v", c.N, c.Today, got, err, c.Days)
		}
	}
}

func TestDaysRefuseBadInput(t *testing.T) {
	if _, err := DayForAlarm("2026-13-01", 9, false); err == nil {
		t.Error("a bad date was accepted")
	}
	if _, err := DayForAlarm("2026-12-02", 24, false); err == nil {
		t.Error("a bad hour was accepted")
	}
	if _, err := LastDays(-1, "2026-12-02"); err == nil {
		t.Error("a negative count was accepted")
	}
}

func TestGuardTurnsPanicsIntoErrors(t *testing.T) {
	f := func() (err error) {
		defer guard(&err)
		var m map[string]int
		m["x"] = 1
		return nil
	}
	if err := f(); err == nil {
		t.Error("the panic wasn't returned")
	}
}

func TestVersion(t *testing.T) {
	if Version() == "" {
		t.Error("no version")
	}
}

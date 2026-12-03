package days

import (
	"encoding/json"
	"os"
	"testing"
)

func TestDaysVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/days.json")
	if err != nil {
		t.Fatal(err)
	}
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
	if err := json.Unmarshal(b, &v); err != nil || len(v.ForAlarm) == 0 || len(v.Last) == 0 {
		t.Fatal("no vectors", err)
	}
	for _, c := range v.ForAlarm {
		d, _ := Parse(c.Date)
		got, err := ForAlarm(d, c.Hour, c.AboutYesterday)
		if err != nil || got.String() != c.Day {
			t.Errorf("ForAlarm(%s, %d, %v) = %s, %v; want %s", c.Date, c.Hour, c.AboutYesterday, got, err, c.Day)
		}
	}
	for _, c := range v.Last {
		d, _ := Parse(c.Today)
		got, err := Last(c.N, d)
		if err != nil || len(got) != len(c.Days) {
			t.Fatalf("Last(%d, %s) = %v, %v", c.N, c.Today, got, err)
		}
		for i := range got {
			if got[i].String() != c.Days[i] {
				t.Errorf("Last(%d, %s)[%d] = %s; want %s", c.N, c.Today, i, got[i], c.Days[i])
			}
		}
	}
}

func TestBadInput(t *testing.T) {
	if _, err := Parse("2026-13-01"); err == nil {
		t.Error("a bad date was accepted")
	}
	if _, err := ForAlarm(Of(2026, 12, 2), 24, false); err == nil {
		t.Error("a bad hour was accepted")
	}
	if _, err := Last(-1, Of(2026, 12, 2)); err == nil {
		t.Error("a negative count was accepted")
	}
	if Of(2026, 12, 32).String() != "2027-01-01" {
		t.Error("Of doesn't roll over")
	}
}

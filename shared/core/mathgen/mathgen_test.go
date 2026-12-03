package mathgen

import (
	"encoding/json"
	"os"
	"testing"
)

func TestVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/numbers.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Rng []struct {
			Seed int64
			Next []int64
		}
		Problems []struct {
			Level   int
			Seed    int64
			Problem Problem
		}
	}
	if err := json.Unmarshal(b, &v); err != nil || len(v.Rng) == 0 || len(v.Problems) == 0 {
		t.Fatal("no vectors", err)
	}
	for _, c := range v.Rng {
		r := New(c.Seed)
		for i, want := range c.Next {
			if got := int64(r.Next()); got != want {
				t.Errorf("seed %d next %d = %d, want %d", c.Seed, i, got, want)
			}
		}
	}
	for _, c := range v.Problems {
		if got := Make(c.Level, c.Seed); got != c.Problem {
			t.Errorf("Make(%d, %d) = %+v, want %+v", c.Level, c.Seed, got, c.Problem)
		}
	}
}

func TestAnswersArePositive(t *testing.T) {
	for seed := int64(-500); seed < 500; seed++ {
		for level := 1; level <= Levels; level++ {
			if p := Make(level, seed); p.Answer <= 0 {
				t.Fatalf("Make(%d, %d) = %+v", level, seed, p)
			}
		}
	}
}

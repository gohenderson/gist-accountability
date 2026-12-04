package model

import (
	"bytes"
	"encoding/json"
	"flag"
	"os"
	"testing"
)

var update = flag.Bool("update", false, "write the canonical forms in vectors/models.json")

type file struct {
	About string `json:"about"`
	Cases []struct {
		About     string          `json:"about"`
		Input     json.RawMessage `json:"input"`
		Canonical json.RawMessage `json:"canonical"`
	} `json:"cases"`
	Errors []struct {
		About string          `json:"about"`
		Input json.RawMessage `json:"input"`
	} `json:"errors"`
}

func star() string { return "*" }

func TestModelVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/models.json")
	if err != nil {
		t.Fatal(err)
	}
	var f file
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 || len(f.Errors) == 0 {
		t.Fatal("no vectors", err)
	}
	for i, c := range f.Cases {
		got, err := Normalize(c.Input, star)
		if err != nil {
			t.Errorf("%s: %v", c.About, err)
			continue
		}
		if *update {
			f.Cases[i].Canonical = got
			continue
		}
		if !sameJSON(got, c.Canonical) {
			t.Errorf("%s:\n got %s\nwant %s", c.About, got, c.Canonical)
		}
		// The canonical form is a fixed point.
		again, err := Normalize(got, star)
		if err != nil || !bytes.Equal(again, got) {
			t.Errorf("%s: canonical form changed when read again: %s", c.About, again)
		}
	}
	for _, c := range f.Errors {
		if _, err := Normalize(c.Input, star); err == nil {
			t.Errorf("%s: no error", c.About)
		}
	}
	if *update {
		var out bytes.Buffer
		e := json.NewEncoder(&out)
		e.SetEscapeHTML(false)
		e.SetIndent("", " ")
		if err := e.Encode(f); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile("../vectors/models.json", out.Bytes(), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

func sameJSON(a, b []byte) bool {
	var x, y any
	if json.Unmarshal(a, &x) != nil || json.Unmarshal(b, &y) != nil {
		return false
	}
	p, _ := json.Marshal(x)
	q, _ := json.Marshal(y)
	return bytes.Equal(p, q)
}

func TestMadeUpIdsAreUsed(t *testing.T) {
	n := 0
	id := func() string { n++; return "new" }
	c, err := Parse([]byte(`{"id":"x","steps":[{"kind":"math"}]}`), id)
	if err != nil || n != 1 || c.Steps[0].ID != "new" {
		t.Errorf("%+v %v %d", c, err, n)
	}
}

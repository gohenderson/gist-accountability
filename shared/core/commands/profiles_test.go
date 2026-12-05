package commands

import (
	"bytes"
	"encoding/json"
	"os"
	"reflect"
	"sort"
	"strings"
	"testing"

	"gist.dev/core/dbx"
	"gist.dev/core/profiles"
)

type pcase struct {
	About       string                      `json:"about"`
	Tables      map[string][]map[string]any `json:"tables"`
	Request     json.RawMessage             `json:"request"`
	Answer      json.RawMessage             `json:"answer,omitempty"`
	Error       string                      `json:"error,omitempty"`
	ProfileRows []map[string]any            `json:"profileAfter"`
	StateRows   []map[string]any            `json:"appStateAfter"`
	Counts      map[string]map[string]int   `json:"countsAfter"`
}

func (m *memDB) loadPlain(tables map[string][]map[string]any) {
	for t, rows := range tables {
		for _, r := range rows {
			x := dbx.Row{}
			for k, v := range r {
				if f, ok := v.(float64); ok && f == float64(int64(f)) {
					v = int64(f)
				}
				x[k] = v
			}
			m.tables[t] = append(m.tables[t], x)
		}
	}
}

func (m *memDB) profilesAfter() ([]map[string]any, []map[string]any, map[string]map[string]int) {
	copyRows := func(rows []dbx.Row) []map[string]any {
		out := []map[string]any{}
		for _, r := range rows {
			x := map[string]any{}
			for k, v := range r {
				x[k] = v
			}
			out = append(out, x)
		}
		return out
	}
	ps := copyRows(m.tables["profile"])
	st := copyRows(m.tables["app_state"])
	sort.Slice(st, func(i, j int) bool { return st[i]["key"].(string) < st[j]["key"].(string) })
	counts := map[string]map[string]int{}
	for _, t := range profiles.Tables {
		counts[t] = map[string]int{}
		for _, r := range m.tables[t] {
			counts[t][r["profile_id"].(string)]++
		}
	}
	return ps, st, counts
}

func TestProfileVectors(t *testing.T) {
	path := "../vectors/profiles.json"
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		About string  `json:"about"`
		Cases []pcase `json:"cases"`
	}
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 {
		t.Fatal("no vectors", err)
	}
	for i := range f.Cases {
		c := &f.Cases[i]
		m := newMemDB(t)
		m.plain = true
		m.loadPlain(c.Tables)
		answer, err := Run(m, c.Request)
		gotErr := ""
		if err != nil {
			gotErr, answer = strings.SplitN(err.Error(), ":", 2)[0], nil
		}
		ps, st, counts := m.profilesAfter()
		if *update {
			c.Answer, c.Error, c.ProfileRows, c.StateRows, c.Counts = answer, gotErr, ps, st, counts
			continue
		}
		if gotErr != c.Error {
			t.Errorf("%s: error %q, want %q", c.About, gotErr, c.Error)
			continue
		}
		if !sameJSON(answer, c.Answer) {
			t.Errorf("%s: answer\n%s\nwant\n%s", c.About, answer, c.Answer)
		}
		got := asJSON(t, []any{ps, st, counts})
		want := asJSON(t, []any{c.ProfileRows, c.StateRows, c.Counts})
		if !reflect.DeepEqual(got, want) {
			t.Errorf("%s: after\n%v\nwant\n%v", c.About, got, want)
		}
	}
	if *update {
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false)
		enc.SetIndent("", " ")
		if err := enc.Encode(f); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, buf.Bytes(), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

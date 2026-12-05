package commands

import (
	"bytes"
	"encoding/json"
	"os"
	"reflect"
	"sort"
	"strings"
	"testing"

	"gist.dev/core/checkins"
	"gist.dev/core/dbx"
	"gist.dev/core/model"
)

// The tables a checkins case compares, each in a fixed order.
var checkinTables = map[string][]string{
	"checkin":         {"profile_id", "id"},
	"checkin_trigger": {"profile_id", "checkin_id", "position"},
	"step":            {"profile_id", "checkin_id", "position"},
	"question":        {"profile_id", "checkin_id", "step_position", "position"},
	"checkin_share":   {"profile_id", "checkin_id", "connection_id"},
	"pending":         {"profile_id", "seq"},
	"deleted_item":    {"profile_id", "item_id"},
	"setting":         {"profile_id", "ns", "key"},
}

type ccase struct {
	About    string                       `json:"about"`
	Checkins map[string][]json.RawMessage `json:"checkins"`
	Pending  []struct {
		Profile string `json:"profile"`
		checkins.Pending
	} `json:"pending"`
	Deleted []struct {
		Profile string `json:"profile"`
		ID      string `json:"id"`
		At      int64  `json:"at"`
	} `json:"deleted"`
	Settings []struct {
		Profile string  `json:"profile"`
		NS      string  `json:"ns"`
		Key     string  `json:"key"`
		Type    string  `json:"type"`
		Value   *string `json:"value"`
	} `json:"settings"`
	Comments []struct {
		Profile string `json:"profile"`
		ID      string `json:"id"`
		Thread  string `json:"thread"`
	} `json:"comments"`
	Request     json.RawMessage             `json:"request"`
	Answer      json.RawMessage             `json:"answer,omitempty"`
	Error       string                      `json:"error,omitempty"`
	TablesAfter map[string][]map[string]any `json:"tablesAfter"`
}

func (m *memDB) loadCheckins(t *testing.T, c ccase) {
	profiles := make([]string, 0, len(c.Checkins))
	for p := range c.Checkins {
		profiles = append(profiles, p)
	}
	sort.Strings(profiles)
	for _, p := range profiles {
		var list []model.Checkin
		for _, raw := range c.Checkins[p] {
			x, err := model.Parse(raw, newID)
			if err != nil {
				t.Fatal(err)
			}
			list = append(list, x)
		}
		if err := checkins.Write(m, p, list, nil); err != nil {
			t.Fatal(err)
		}
	}
	byProfile := map[string][]checkins.Pending{}
	for _, x := range c.Pending {
		byProfile[x.Profile] = append(byProfile[x.Profile], x.Pending)
	}
	for p, l := range byProfile {
		_ = checkins.WritePending(m, p, l)
	}
	for _, d := range c.Deleted {
		m.tables["deleted_item"] = append(m.tables["deleted_item"], dbx.Row{"profile_id": d.Profile, "item_id": d.ID, "deleted_at": d.At})
	}
	for _, x := range c.Settings {
		var v dbx.Value
		if x.Value != nil {
			v = *x.Value
		}
		m.tables["setting"] = append(m.tables["setting"], dbx.Row{"profile_id": x.Profile, "ns": x.NS, "key": x.Key, "type": x.Type, "value": v})
	}
	for _, x := range c.Comments {
		m.comments[[2]string{x.Profile, x.ID}] = dbx.Row{"id": x.ID, "thread": x.Thread, "text": "", "author_name": "", "mine": int64(0),
			"via": "", "created_at": int64(0), "updated_at": int64(0), "deleted": int64(0), "got_at": int64(0)}
	}
}

func (m *memDB) checkinTablesAfter() map[string][]map[string]any {
	out := map[string][]map[string]any{}
	for t, key := range checkinTables {
		rows := []map[string]any{}
		for _, r := range m.tables[t] {
			x := map[string]any{}
			for k, v := range r {
				x[k] = v
			}
			rows = append(rows, x)
		}
		sort.Slice(rows, func(i, j int) bool {
			for _, c := range key {
				if rows[i][c] != rows[j][c] {
					return less(rows[i][c], rows[j][c])
				}
			}
			return false
		})
		out[t] = rows
	}
	comments := []map[string]any{}
	for k, r := range m.comments {
		comments = append(comments, map[string]any{"profile_id": k[0], "id": k[1], "thread": r["thread"]})
	}
	sort.Slice(comments, func(i, j int) bool {
		return comments[i]["profile_id"].(string)+"\x00"+comments[i]["id"].(string) < comments[j]["profile_id"].(string)+"\x00"+comments[j]["id"].(string)
	})
	out["comment"] = comments
	return out
}

// asJSON: a value as it reads back from the file (numbers as float64).
func asJSON(t *testing.T, v any) any {
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	var x any
	_ = json.Unmarshal(b, &x)
	return x
}

func TestCheckinVectors(t *testing.T) {
	path := "../vectors/checkins.json"
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		About string  `json:"about"`
		Cases []ccase `json:"cases"`
	}
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 {
		t.Fatal("no vectors", err)
	}
	for i := range f.Cases {
		c := &f.Cases[i]
		m := newMemDB(t)
		m.loadCheckins(t, *c)
		answer, err := Run(m, c.Request)
		gotErr := ""
		if err != nil {
			gotErr, answer = strings.SplitN(err.Error(), ":", 2)[0], nil
			m = newMemDB(t)
			m.loadCheckins(t, *c)
		}
		tables := m.checkinTablesAfter()
		if *update {
			c.Answer, c.Error, c.TablesAfter = answer, gotErr, tables
			continue
		}
		if gotErr != c.Error {
			t.Errorf("%s: error %q, want %q", c.About, gotErr, c.Error)
			continue
		}
		if !sameJSON(answer, c.Answer) {
			t.Errorf("%s: answer\n%s\nwant\n%s", c.About, answer, c.Answer)
		}
		if got, want := asJSON(t, tables), asJSON(t, c.TablesAfter); !reflect.DeepEqual(got, want) {
			t.Errorf("%s: tables after\n%v\nwant\n%v", c.About, got, want)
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

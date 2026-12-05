package commands

import (
	"bytes"
	"encoding/json"
	"os"
	"strings"
	"testing"

	"gist.dev/core/checkins"
	"gist.dev/core/dbx"
	"gist.dev/core/model"
	"gist.dev/core/results"
)

type bcase struct {
	About    string            `json:"about"`
	Checkins []json.RawMessage `json:"checkins"`
	Slots    []struct {
		CheckinID string          `json:"checkinId"`
		Day       string          `json:"day"`
		Time      string          `json:"time"`
		Slot      json.RawMessage `json:"slot"`
	} `json:"slots"`
	Comments []commentRow    `json:"comments"`
	Request  json.RawMessage `json:"request"`
	Answer   json.RawMessage `json:"answer,omitempty"`
	Error    string          `json:"error,omitempty"`
}

func (m *memDB) loadBackup(t *testing.T, c bcase) {
	var list []model.Checkin
	for _, raw := range c.Checkins {
		x, err := model.Parse(raw, newID)
		if err != nil {
			t.Fatal(err)
		}
		list = append(list, x)
	}
	if err := checkins.Write(m, "p", list, nil); err != nil {
		t.Fatal(err)
	}
	for _, s := range c.Slots {
		slot, _ := results.FromJSON(s.Slot)
		if err := results.Put(m, "p", results.Key{CheckinID: s.CheckinID, Day: s.Day, Time: s.Time}, slot); err != nil {
			t.Fatal(err)
		}
	}
	for _, r := range c.Comments {
		m.comments[[2]string{"p", r.ID}] = dbx.Row{"id": r.ID, "thread": r.Thread, "text": r.Text, "author_name": r.Name,
			"mine": b2i(r.Mine), "via": r.Via, "created_at": r.At, "updated_at": r.UpdatedAt, "deleted": b2i(r.Deleted), "got_at": r.GotAt}
	}
}

func TestBackupVectors(t *testing.T) {
	path := "../vectors/backup.json"
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		About string  `json:"about"`
		Cases []bcase `json:"cases"`
	}
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 {
		t.Fatal("no vectors", err)
	}
	for i := range f.Cases {
		c := &f.Cases[i]
		m := newMemDB(t)
		m.loadBackup(t, *c)
		answer, err := Run(m, c.Request)
		gotErr := ""
		if err != nil {
			gotErr, answer = strings.SplitN(err.Error(), ":", 2)[0], nil
		}
		if *update {
			c.Answer, c.Error = answer, gotErr
			continue
		}
		if gotErr != c.Error {
			t.Errorf("%s: error %q, want %q", c.About, gotErr, c.Error)
			continue
		}
		if !sameJSON(answer, c.Answer) {
			t.Errorf("%s: answer\n%s\nwant\n%s", c.About, answer, c.Answer)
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

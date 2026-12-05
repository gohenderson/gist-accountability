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
)

type slotRow struct {
	Profile   string  `json:"profile"`
	CheckinID string  `json:"checkinId"`
	Day       string  `json:"day"`
	Time      string  `json:"time"`
	Status    string  `json:"status"`
	Early     int64   `json:"early"`
	Soft      int64   `json:"soft"`
	RangAt    *int64  `json:"rangAt"`
	TookStart *int64  `json:"tookStart"`
	TookSteps *int64  `json:"tookSteps"`
	ChangedAt *int64  `json:"changedAt"`
	Extra     *string `json:"extra"`
}

type answerRow struct {
	Profile   string  `json:"profile"`
	CheckinID string  `json:"checkinId"`
	Day       string  `json:"day"`
	Time      string  `json:"time"`
	Question  string  `json:"question"`
	YesNo     *int64  `json:"yesNo"`
	Value     *string `json:"value"`
}

type rcase struct {
	About        string          `json:"about"`
	Slots        []slotRow       `json:"slots"`
	Answers      []answerRow     `json:"answers"`
	Request      json.RawMessage `json:"request"`
	Answer       json.RawMessage `json:"answer,omitempty"`
	Error        string          `json:"error,omitempty"`
	SlotsAfter   []slotRow       `json:"slotsAfter"`
	AnswersAfter []answerRow     `json:"answersAfter"`
}

func iv(p *int64) dbx.Value {
	if p == nil {
		return nil
	}
	return *p
}

func sv(p *string) dbx.Value {
	if p == nil {
		return nil
	}
	return *p
}

func ip(v dbx.Value) *int64 {
	if n, ok := v.(int64); ok {
		return &n
	}
	return nil
}

func sp(v dbx.Value) *string {
	if s, ok := v.(string); ok {
		return &s
	}
	return nil
}

func (m *memDB) loadResults(c rcase) {
	for _, r := range c.Slots {
		m.tables["slot_result"] = append(m.tables["slot_result"], dbx.Row{"profile_id": r.Profile, "checkin_id": r.CheckinID, "day": r.Day,
			"time": r.Time, "status": r.Status, "early": r.Early, "soft": r.Soft, "rang_at": iv(r.RangAt), "took_start_s": iv(r.TookStart),
			"took_steps_s": iv(r.TookSteps), "changed_at": iv(r.ChangedAt), "extra": sv(r.Extra)})
	}
	for _, a := range c.Answers {
		m.tables["answer"] = append(m.tables["answer"], dbx.Row{"profile_id": a.Profile, "checkin_id": a.CheckinID, "day": a.Day,
			"time": a.Time, "question_id": a.Question, "yes_no": iv(a.YesNo), "value": sv(a.Value)})
	}
}

func (m *memDB) resultRows() ([]slotRow, []answerRow) {
	str := func(v dbx.Value) string { s, _ := v.(string); return s }
	ss := []slotRow{}
	for _, r := range m.tables["slot_result"] {
		e, _ := r["early"].(int64)
		so, _ := r["soft"].(int64)
		ss = append(ss, slotRow{str(r["profile_id"]), str(r["checkin_id"]), str(r["day"]), str(r["time"]), str(r["status"]), e, so,
			ip(r["rang_at"]), ip(r["took_start_s"]), ip(r["took_steps_s"]), ip(r["changed_at"]), sp(r["extra"])})
	}
	sort.Slice(ss, func(i, j int) bool {
		return strings.Join([]string{ss[i].Profile, ss[i].CheckinID, ss[i].Day, ss[i].Time}, "\x00") <
			strings.Join([]string{ss[j].Profile, ss[j].CheckinID, ss[j].Day, ss[j].Time}, "\x00")
	})
	as := []answerRow{}
	for _, r := range m.tables["answer"] {
		as = append(as, answerRow{str(r["profile_id"]), str(r["checkin_id"]), str(r["day"]), str(r["time"]), str(r["question_id"]),
			ip(r["yes_no"]), sp(r["value"])})
	}
	sort.Slice(as, func(i, j int) bool {
		return strings.Join([]string{as[i].Profile, as[i].CheckinID, as[i].Day, as[i].Time, as[i].Question}, "\x00") <
			strings.Join([]string{as[j].Profile, as[j].CheckinID, as[j].Day, as[j].Time, as[j].Question}, "\x00")
	})
	return ss, as
}

func TestResultVectors(t *testing.T) {
	path := "../vectors/results.json"
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		About string  `json:"about"`
		Cases []rcase `json:"cases"`
	}
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 {
		t.Fatal("no vectors", err)
	}
	for i := range f.Cases {
		c := &f.Cases[i]
		m := newMemDB(t)
		m.loadResults(*c)
		answer, err := Run(m, c.Request)
		gotErr := ""
		if err != nil {
			gotErr = strings.SplitN(err.Error(), ":", 2)[0]
			answer = nil
		}
		ss, as := m.resultRows()
		if gotErr != "" {
			// A refused call leaves the rows as they were (the app's transaction is rolled back).
			m = newMemDB(t)
			m.loadResults(*c)
			ss, as = m.resultRows()
		}
		if *update {
			c.Answer, c.Error, c.SlotsAfter, c.AnswersAfter = answer, gotErr, ss, as
			continue
		}
		if gotErr != c.Error {
			t.Errorf("%s: error %q, want %q", c.About, gotErr, c.Error)
			continue
		}
		if !sameJSON(answer, c.Answer) {
			t.Errorf("%s: answer\n%s\nwant\n%s", c.About, answer, c.Answer)
		}
		if !reflect.DeepEqual(ss, c.SlotsAfter) {
			t.Errorf("%s: slots after\n%v\nwant\n%v", c.About, ss, c.SlotsAfter)
		}
		if !reflect.DeepEqual(as, c.AnswersAfter) {
			t.Errorf("%s: answers after\n%v\nwant\n%v", c.About, as, c.AnswersAfter)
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

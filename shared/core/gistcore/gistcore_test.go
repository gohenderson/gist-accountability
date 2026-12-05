package gistcore

import (
	"encoding/json"
	"os"
	"strings"
	"testing"
)

// The facade only converts: these check the conversions (JSON shapes, "" for none, errors,
// panics) and run the shared files' JSON-shaped cases through it. The rules themselves are
// tested in their domain packages.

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

func TestVersion(t *testing.T) {
	if Version() != "10" {
		t.Error("version")
	}
}

func TestGuardTurnsPanicsIntoErrors(t *testing.T) {
	f := func() (err error) {
		defer guard(&err)
		var m map[string]int
		m["x"] = 1
		return nil
	}
	if err := f(); err == nil || err.Error()[:9] != "internal:" {
		t.Errorf("the panic came back as %v", err)
	}
}

func TestDays(t *testing.T) {
	if d, err := DayForAlarm("2026-12-02", 3, false); err != nil || d != "2026-12-01" {
		t.Error(d, err)
	}
	if l, err := LastDays(2, "2028-03-01"); err != nil || l != `["2028-03-01","2028-02-29"]` {
		t.Error(l, err)
	}
	if l, err := LastDays(0, "2028-03-01"); err != nil || l != `[]` {
		t.Error(l, err)
	}
	if _, err := DayForAlarm("x", 3, false); err == nil {
		t.Error("a bad day was accepted")
	}
}

func TestPreviewsThroughTheFacade(t *testing.T) {
	var v struct {
		DecodePreview []struct {
			Text    string
			Preview json.RawMessage
		}
	}
	vectors(t, "links.json", &v)
	for _, c := range v.DecodePreview {
		got, err := DecodePreview(c.Text)
		if err != nil {
			t.Fatal(err)
		}
		if string(c.Preview) == "null" {
			if got != "" {
				t.Errorf("DecodePreview(%q) = %s, want \"\"", c.Text, got)
			}
			continue
		}
		var a, b any
		_ = json.Unmarshal([]byte(got), &a)
		_ = json.Unmarshal(c.Preview, &b)
		if a == nil || !jsonEqual(a, b) {
			t.Errorf("DecodePreview(%q) = %s, want %s", c.Text, got, c.Preview)
		}
		// What DecodePreview gives, EncodePreview takes, and it decodes the same again (a count
		// without a sample doesn't travel).
		var p struct {
			Sample []string
			Count  int
		}
		_ = json.Unmarshal([]byte(got), &p)
		if len(p.Sample) == 0 && p.Count != 0 {
			continue
		}
		enc, err := EncodePreview(got)
		if err != nil {
			t.Fatal(err)
		}
		if again, _ := DecodePreview(enc); again != got {
			t.Errorf("round trip %s -> %s", got, again)
		}
	}
	if _, err := EncodePreview("nope"); err == nil {
		t.Error("a bad preview was accepted")
	}
	if e, _ := EncodePreview(`{"name":null,"device":null,"sample":[],"count":0}`); e != "e30" {
		t.Errorf("empty preview %s", e)
	}
}

func jsonEqual(a, b any) bool {
	x, _ := json.Marshal(a)
	y, _ := json.Marshal(b)
	return string(x) == string(y)
}

func TestInvitesThroughTheFacade(t *testing.T) {
	code, err := InviteCode("c", make([]byte, 10), make([]byte, 10))
	if err != nil {
		t.Fatal(err)
	}
	s, err := ParseInvite(code)
	if err != nil || s != `{"kind":"c","fingerprint":"AAAAAAAAAAAAAA==","token":"AAAAAAAAAAAAAA=="}` {
		t.Errorf("ParseInvite = %s %v", s, err)
	}
	if s, err := ParseInvite("hello"); err != nil || s != "" {
		t.Errorf("not an invite gave %q %v", s, err)
	}
	if _, err := InviteCode("", nil, nil); err == nil {
		t.Error("no kind was accepted")
	}
}

func TestKeysThroughTheFacade(t *testing.T) {
	s, err := NewKeyPair()
	if err != nil {
		t.Fatal(err)
	}
	var k struct{ Public, Private string }
	if err := json.Unmarshal([]byte(s), &k); err != nil || k.Public == "" || k.Private == "" {
		t.Fatalf("NewKeyPair = %s", s)
	}
	if err := CheckKeyPair(k.Public, k.Private); err != nil {
		t.Error(err)
	}
	key, err := SharedKey(k.Private, k.Public, "l")
	if err != nil {
		t.Fatal(err)
	}
	sealed, _ := Seal(key, "a", []byte("hi"))
	if p, err := Open(key, "a", sealed); err != nil || string(p) != "hi" {
		t.Error("open")
	}
	if _, err := Open(key, "b", sealed); err == nil {
		t.Error("a moved file opened")
	}
}

func TestCodesThroughTheFacade(t *testing.T) {
	var v struct {
		ParseCode []struct {
			Text string
			Code json.RawMessage
		}
	}
	vectors(t, "codes.json", &v)
	for _, c := range v.ParseCode {
		got, err := ParseEasyCode(c.Text)
		if err != nil {
			t.Fatal(err)
		}
		if string(c.Code) == "null" {
			if got != "" {
				t.Errorf("ParseEasyCode(%q) = %s, want \"\"", c.Text, got)
			}
			continue
		}
		var j easyCodeJSON
		if json.Unmarshal([]byte(got), &j) != nil {
			t.Fatalf("ParseEasyCode(%q) = %q", c.Text, got)
		}
		// What ParseEasyCode gives, EasyCodeQR takes, and it reads back the same.
		qr, err := EasyCodeQR(got)
		if err != nil {
			t.Fatal(err)
		}
		if again, _ := ParseEasyCode(qr); again != got {
			t.Errorf("round trip %s -> %s", got, again)
		}
	}
	if _, err := EasyCodeQR("{}"); err == nil {
		t.Error("a code with no kind was accepted")
	}
	if DeviceID("nope") != "" {
		t.Error("DeviceID of nothing")
	}
	if n, err := FolderName("p1", "Personal", "[]"); err != nil || n[:11] != "Personal - " {
		t.Error(n, err)
	}
	if _, err := FolderName("p1", "Personal", "nope"); err == nil {
		t.Error("bad taken names were accepted")
	}
	if id, err := NewID(); err != nil || len(id) != 8 {
		t.Error(id, err)
	}
}

func TestTimeThroughTheFacade(t *testing.T) {
	var v struct {
		Zones map[string]json.RawMessage
		Plans []struct {
			Zone        string
			Plan        json.RawMessage
			Now         int64
			Count       int
			Occurrences json.RawMessage
		}
	}
	vectors(t, "time.json", &v)
	for _, c := range v.Plans {
		got, err := Occurrences(string(c.Plan), c.Now, string(v.Zones[c.Zone]), c.Count)
		if err != nil {
			t.Fatal(err)
		}
		var a, b any
		_ = json.Unmarshal([]byte(got), &a)
		_ = json.Unmarshal(c.Occurrences, &b)
		if !jsonEqual(a, b) {
			t.Errorf("Occurrences = %s, want %s", got, c.Occurrences)
		}
	}
	ny := string(v.Zones["America/New_York"])
	if ms, err := ZoneResolve(ny, "2026-03-08", 2, 30); err != nil || ms != 1772955000000 {
		t.Error("ZoneResolve", ms, err)
	}
	if o, err := ZoneOffset(ny, 1772955000000); err != nil || o != -4*3600 {
		t.Error("ZoneOffset", o, err)
	}
	if _, err := ZoneOffset("nope", 0); err == nil {
		t.Error("a bad zone was accepted")
	}
	if _, err := RepeatMatches(`{"kind":"daily"}`, "nope"); err == nil {
		t.Error("a bad day was accepted")
	}
	if i, _ := NearestTime(`[]`, 1, 0); i != -1 {
		t.Error("NearestTime of none")
	}
	if s, _ := ParseCoordinates("40.5, -74"); s != "[40.5,-74]" {
		t.Error("ParseCoordinates", s)
	}
	if s, _ := ParseCoordinates("nope"); s != "" {
		t.Error("ParseCoordinates of nothing", s)
	}
	if ok, _ := LocationAllows("at", "", 9999, true); !ok {
		t.Error("no place allows")
	}
	if ok, _ := RunEventRings(true, `{"kind":"run-start"}`, -1, "2026-03-09", 7, 0, false); !ok {
		t.Error("RunEventRings")
	}
}

func TestNumbersThroughTheFacade(t *testing.T) {
	if s, err := MathProblem(1, 0); err != nil || s == "" {
		t.Error(s, err)
	}
	if s, _ := RngNext(0, 1); s != `["-2152535657050944081"]` {
		t.Error("RngNext", s)
	}
	if s, _ := Score(`[]`, `{}`, `["2026-03-09"]`); s != -1 {
		t.Error("Score of nothing", s)
	}
	if a, _ := AverageScore(`[null, 0.5]`); a != 0.5 {
		t.Error("AverageScore", a)
	}
	if m, _ := Median(`[]`); m != -1 {
		t.Error("Median of nothing", m)
	}
	if m, _ := DayMark(`{"id":"q"}`, `{"07:00":{"status":"answered","answers":{"q":false}}}`); m != "ON_TRACK" {
		t.Error("a question with no type is yes/no, and no is good by default", m)
	}
	if s, _ := LoggedDays(`{}`, `[]`); s != "[]" {
		t.Error("LoggedDays", s)
	}
	if s, _ := GroupSort(`[{"id":"b","name":"b"},{"id":"a","name":"A"}]`, "name"); s != `["a","b"]` {
		t.Error("GroupSort", s)
	}
	if s, _ := GroupByCategory(`[{"id":"a","name":"x","category":" "}]`, `[]`); s != `[{"name":"Other","items":["a"]}]` {
		t.Error("GroupByCategory", s)
	}
	s, err := RunStep("", "", false, 1000, 10)
	if err != nil || s != `{"state":{"samples":[[1000,10]],"running":false,"fastSince":null,"runStart":0,"lastFast":0},"event":null}` {
		t.Error("RunStep", s, err)
	}
	var next struct{ State json.RawMessage }
	_ = json.Unmarshal([]byte(s), &next)
	if c, err := RunCadence("", string(next.State), 1000); err != nil || c != 0 {
		t.Error("RunCadence", c, err)
	}
	if _, err := RunStep("", "nope", true, 0, 0); err == nil {
		t.Error("a bad state was accepted")
	}
}

func TestCheckinsThroughTheFacade(t *testing.T) {
	s, err := NormalizeCheckin(`{"id":"x","steps":[{"kind":"math"}]}`)
	if err != nil {
		t.Fatal(err)
	}
	var c struct {
		Steps []struct{ ID string }
	}
	if json.Unmarshal([]byte(s), &c) != nil || len(c.Steps) != 1 || len(c.Steps[0].ID) != 8 {
		t.Errorf("NormalizeCheckin = %s", s)
	}
	if _, err := NormalizeCheckin(`{"name":"no id"}`); err == nil || err.Error()[:8] != "invalid:" {
		t.Errorf("a check-in without an id: %v", err)
	}
}

func TestBenchEcho(t *testing.T) {
	s, err := BenchEcho(`[{"a":1}]`)
	if err != nil || !strings.Contains(s, `"data":[{"a":1}]`) {
		t.Error(s, err)
	}
	if ns, err := BenchEchoNanos(`[{"a":1}]`); err != nil || ns < 0 {
		t.Error(ns, err)
	}
	if _, err := BenchEcho("nope"); err == nil {
		t.Error("not JSON was accepted")
	}
}

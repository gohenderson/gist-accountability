package gistcore

import (
	"encoding/json"
	"os"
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
	if Version() != "4" {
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

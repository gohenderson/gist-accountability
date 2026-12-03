package gistcore

import (
	"bytes"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

// The shared sync test file both apps check (shared/sync/files/vectors.json).
type syncVectors struct {
	A, B         struct{ Public, Private string }
	Link         string
	SharedKeyHex string
	Code         string
	Seal         struct{ NonceHex, Label, Plain, SealedBase64 string }
	Invite       struct{ Kind, FingerprintHex, TokenHex, Code, Qr string }
	Proof        struct {
		Scope, Side, PublicKey, Proof string
		JoinedAt                      int64
	}
	Devices struct {
		Group  string
		Invite struct{ Kind, FingerprintHex, TokenHex, Code, Qr string }
	}
	Easy struct {
		DeviceID   string `json:"deviceId"`
		AnswerFile string
	}
	Preview struct {
		TokenHex, Name, Device, Encoded, Sealed, Declined string
		Sample                                            []string
		Count                                             int
	}
}

func syncFile(t *testing.T) syncVectors {
	t.Helper()
	b, err := os.ReadFile("../../sync/files/vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v syncVectors
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func unhex(t *testing.T, s string) []byte {
	t.Helper()
	b, err := hex.DecodeString(s)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func TestSharedKeyMatchesBothSides(t *testing.T) {
	v := syncFile(t)
	ab, err := SharedKey(v.A.Private, v.B.Public, v.Link)
	if err != nil {
		t.Fatal(err)
	}
	ba, err := SharedKey(v.B.Private, v.A.Public, v.Link)
	if err != nil {
		t.Fatal(err)
	}
	if hex.EncodeToString(ab) != v.SharedKeyHex || !bytes.Equal(ab, ba) {
		t.Errorf("shared key %x / %x, want %s", ab, ba, v.SharedKeyHex)
	}
	if PairCode(v.A.Public, v.B.Public) != v.Code {
		t.Errorf("pair code %s, want %s", PairCode(v.A.Public, v.B.Public), v.Code)
	}
	if CheckKeyPair(v.A.Public, v.A.Private) != nil || CheckKeyPair(v.A.Public, v.B.Private) == nil {
		t.Error("CheckKeyPair")
	}
}

func TestSealMatchesTheSharedFile(t *testing.T) {
	v := syncFile(t)
	key := unhex(t, v.SharedKeyHex)
	got, err := seal(key, v.Seal.Label, []byte(v.Seal.Plain), unhex(t, v.Seal.NonceHex))
	if err != nil || base64.StdEncoding.EncodeToString(got) != v.Seal.SealedBase64 {
		t.Fatalf("sealed %s, %v", base64.StdEncoding.EncodeToString(got), err)
	}
	s, err := Seal(key, "x", []byte("hello"))
	if err != nil {
		t.Fatal(err)
	}
	if p, err := Open(key, "x", s); err != nil || string(p) != "hello" {
		t.Errorf("open of seal: %q %v", p, err)
	}
	if s2, _ := Seal(key, "x", []byte("hello")); bytes.Equal(s, s2) {
		t.Error("two seals were the same")
	}
}

func TestNewKeysWork(t *testing.T) {
	var a, b struct{ Public, Private string }
	for _, k := range []*struct{ Public, Private string }{&a, &b} {
		s, err := NewKeyPair()
		if err != nil {
			t.Fatal(err)
		}
		if err := json.Unmarshal([]byte(s), k); err != nil {
			t.Fatal(err)
		}
		if err := CheckKeyPair(k.Public, k.Private); err != nil {
			t.Fatal(err)
		}
	}
	ab, _ := SharedKey(a.Private, b.Public, "l")
	ba, _ := SharedKey(b.Private, a.Public, "l")
	if len(ab) != 32 || !bytes.Equal(ab, ba) {
		t.Error("new keys don't agree")
	}
	if tok, err := NewToken(); err != nil || len(tok) != TokenSize {
		t.Error("NewToken")
	}
	if _, err := SharedKey("bad", b.Public, "l"); err == nil {
		t.Error("a bad key was accepted")
	}
}

func TestInvitesMatchTheSharedFile(t *testing.T) {
	v := syncFile(t)
	for _, inv := range []struct{ Kind, FingerprintHex, TokenHex, Code, Qr string }{v.Invite, v.Devices.Invite} {
		code, err := InviteCode(inv.Kind, unhex(t, inv.FingerprintHex), unhex(t, inv.TokenHex))
		if err != nil || code != inv.Code {
			t.Errorf("code %s, want %s", code, inv.Code)
		}
	}
	p := v.Proof
	if got := JoinProof(unhex(t, v.Invite.TokenHex), p.Scope, p.Side, p.PublicKey, p.JoinedAt); got != p.Proof {
		t.Errorf("proof %s, want %s", got, p.Proof)
	}
	if got := hex.EncodeToString(Fingerprint(v.A.Public)); got != v.Invite.FingerprintHex {
		t.Errorf("fingerprint %s, want %s", got, v.Invite.FingerprintHex)
	}
}

func TestHandshakeMatchesTheSharedFile(t *testing.T) {
	v := syncFile(t)
	pv := v.Preview
	sample, _ := json.Marshal(pv.Sample)
	enc, err := EncodePreview(pv.Name, pv.Device, true, true, string(sample), pv.Count)
	if err != nil || enc != pv.Encoded {
		t.Errorf("encoded %s, want %s", enc, pv.Encoded)
	}
	token := unhex(t, pv.TokenHex)
	if string(DeclineMark(token)) != pv.Declined {
		t.Errorf("decline mark %s", DeclineMark(token))
	}
	s, err := SealPreview(token, enc)
	if err != nil {
		t.Fatal(err)
	}
	a, _ := OpenPreview(token, s)
	b, _ := OpenPreview(token, []byte(pv.Sealed))
	if a == "" || a != b {
		t.Errorf("opened %s / %s", a, b)
	}
	if AnswerFile(v.Easy.DeviceID) != v.Easy.AnswerFile {
		t.Errorf("answer file %s", AnswerFile(v.Easy.DeviceID))
	}
	if e, _ := EncodePreview("", "", false, false, "", 0); e != "e30" {
		t.Errorf("empty preview %s", e)
	}
}

type previewWant struct {
	Name   *string
	Device *string
	Sample []string
	Count  int
}

func previewOf(t *testing.T, s string) *previewWant {
	t.Helper()
	if s == "" {
		return nil
	}
	var p previewWant
	if err := json.Unmarshal([]byte(s), &p); err != nil {
		t.Fatal(err)
	}
	return &p
}

func TestLinksVectors(t *testing.T) {
	var v struct {
		Hkdf []struct {
			SecretHex, SaltHex, InfoHex, OutHex string
			Length                              int
		}
		PairCode []struct{ A, B, Code string }
		Base32   []struct{ Hex, Text string }
		Unbase32 []struct {
			Text string
			Hex  *string
		}
		Fingerprint []struct{ PublicKey, Hex string }
		InviteCode  []struct{ Kind, FingerprintHex, TokenHex, Code string }
		ParseInvite []struct {
			Text   string
			Invite *struct{ Kind, FingerprintHex, TokenHex string }
		}
		Proof []struct {
			TokenHex, Scope, Side, PublicKey, Proof string
			JoinedAt                                int64
		}
		Open []struct {
			KeyHex, Label, SealedBase64 string
			Plain                       *string
		}
		AnswerFile []struct {
			DeviceID string `json:"deviceId"`
			File     string
		}
		DecodePreview []struct {
			Text    string
			Preview *previewWant
		}
		OpenPreview []struct {
			TokenHex, Sealed string
			Preview          *previewWant
		}
		DeclineMark []struct{ TokenHex, Mark string }
	}
	vectors(t, "links.json", &v)
	for _, c := range v.Hkdf {
		got, err := Hkdf(unhex(t, c.SecretHex), unhex(t, c.SaltHex), unhex(t, c.InfoHex), c.Length)
		if err != nil || hex.EncodeToString(got) != c.OutHex {
			t.Errorf("hkdf %x %v", got, err)
		}
	}
	for _, c := range v.PairCode {
		if PairCode(c.A, c.B) != c.Code {
			t.Errorf("pair code %s", PairCode(c.A, c.B))
		}
	}
	for _, c := range v.Base32 {
		if got := Base32(unhex(t, c.Hex)); got != c.Text {
			t.Errorf("base32(%s) = %s, want %s", c.Hex, got, c.Text)
		}
	}
	for _, c := range v.Unbase32 {
		got, err := Unbase32(c.Text)
		if c.Hex == nil {
			if err == nil {
				t.Errorf("unbase32(%q) = %x, want an error", c.Text, got)
			}
		} else if err != nil || hex.EncodeToString(got) != *c.Hex {
			t.Errorf("unbase32(%q) = %x %v, want %s", c.Text, got, err, *c.Hex)
		}
	}
	for _, c := range v.Fingerprint {
		if hex.EncodeToString(Fingerprint(c.PublicKey)) != c.Hex {
			t.Error("fingerprint")
		}
	}
	for _, c := range v.InviteCode {
		if got, _ := InviteCode(c.Kind, unhex(t, c.FingerprintHex), unhex(t, c.TokenHex)); got != c.Code {
			t.Errorf("invite code %s, want %s", got, c.Code)
		}
	}
	if _, err := InviteCode("", nil, nil); err == nil {
		t.Error("a bad kind was accepted")
	}
	for _, c := range v.ParseInvite {
		s, err := ParseInvite(c.Text)
		if err != nil {
			t.Fatal(err)
		}
		if c.Invite == nil {
			if s != "" {
				t.Errorf("ParseInvite(%q) = %s, want none", c.Text, s)
			}
			continue
		}
		var got invite
		if err := json.Unmarshal([]byte(s), &got); err != nil {
			t.Errorf("ParseInvite(%q) = %q", c.Text, s)
			continue
		}
		if got.Kind != c.Invite.Kind || hex.EncodeToString(got.Fingerprint) != c.Invite.FingerprintHex || hex.EncodeToString(got.Token) != c.Invite.TokenHex {
			t.Errorf("ParseInvite(%q) = %+v", c.Text, got)
		}
	}
	for _, c := range v.Proof {
		if JoinProof(unhex(t, c.TokenHex), c.Scope, c.Side, c.PublicKey, c.JoinedAt) != c.Proof {
			t.Error("proof")
		}
	}
	for i, c := range v.Open {
		sealed, _ := base64.StdEncoding.DecodeString(c.SealedBase64)
		got, err := Open(unhex(t, c.KeyHex), c.Label, sealed)
		if c.Plain == nil {
			if err == nil {
				t.Errorf("open %d = %q, want an error", i, got)
			}
		} else if err != nil || string(got) != *c.Plain {
			t.Errorf("open %d = %q %v", i, got, err)
		}
	}
	for _, c := range v.AnswerFile {
		if AnswerFile(c.DeviceID) != c.File {
			t.Errorf("AnswerFile(%q) = %s", c.DeviceID, AnswerFile(c.DeviceID))
		}
	}
	for _, c := range v.DecodePreview {
		s, err := DecodePreview(c.Text)
		if got := previewOf(t, s); err != nil || !reflect.DeepEqual(got, c.Preview) {
			t.Errorf("DecodePreview(%q) = %s %v, want %+v", c.Text, s, err, c.Preview)
		}
	}
	for _, c := range v.OpenPreview {
		s, err := OpenPreview(unhex(t, c.TokenHex), []byte(c.Sealed))
		if got := previewOf(t, s); err != nil || !reflect.DeepEqual(got, c.Preview) {
			t.Errorf("OpenPreview = %s %v", s, err)
		}
	}
	for _, c := range v.DeclineMark {
		if string(DeclineMark(unhex(t, c.TokenHex))) != c.Mark {
			t.Error("decline mark")
		}
	}
}

func TestTakeUTF16(t *testing.T) {
	if takeUTF16("ab😀c", 3) != "ab" || takeUTF16("ab😀c", 4) != "ab😀" || takeUTF16("abc", 9) != "abc" {
		t.Error("takeUTF16")
	}
}

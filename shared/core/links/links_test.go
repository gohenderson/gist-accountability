package links

import (
	"bytes"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

func load(t *testing.T, path string, v any) {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(b, v); err != nil {
		t.Fatal(err)
	}
}

// The shared sync test file both apps check (shared/sync/files/vectors.json).
type syncVectors struct {
	A, B         KeyPair
	Link         string
	SharedKeyHex string
	Code         string
	Seal         struct{ NonceHex, Label, Plain, SealedBase64 string }
	Invite       inviteVector
	Proof        struct {
		Scope, Side, PublicKey, Proof string
		JoinedAt                      int64
	}
	Devices struct{ Invite inviteVector }
	Easy    struct {
		DeviceID   string `json:"deviceId"`
		AnswerFile string
	}
	Preview struct {
		TokenHex, Name, Device, Encoded, Sealed, Declined string
		Sample                                            []string
		Count                                             int
	}
}

type inviteVector struct{ Kind, FingerprintHex, TokenHex, Code, Qr string }

func syncFile(t *testing.T) syncVectors {
	var v syncVectors
	load(t, "../../sync/files/vectors.json", &v)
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
	if v.A.Check() != nil || (KeyPair{v.A.Public, v.B.Private}).Check() == nil {
		t.Error("Check")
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
	a, err := NewKeyPair()
	if err != nil {
		t.Fatal(err)
	}
	b, _ := NewKeyPair()
	if a.Check() != nil || b.Check() != nil {
		t.Fatal("new keys aren't pairs")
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
	for _, c := range []inviteVector{v.Invite, v.Devices.Invite} {
		inv := Invite{c.Kind[0], unhex(t, c.FingerprintHex), unhex(t, c.TokenHex)}
		if inv.Code() != c.Code || inv.QR() != c.Qr {
			t.Errorf("code %s / %s, want %s / %s", inv.Code(), inv.QR(), c.Code, c.Qr)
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
	p := Preview{pv.Name, pv.Device, pv.Sample, pv.Count}
	if p.Encode() != pv.Encoded {
		t.Errorf("encoded %s, want %s", p.Encode(), pv.Encoded)
	}
	token := unhex(t, pv.TokenHex)
	if string(DeclineMark(token)) != pv.Declined {
		t.Errorf("decline mark %s", DeclineMark(token))
	}
	s, err := SealPreview(token, p.Encode())
	if err != nil {
		t.Fatal(err)
	}
	a, okA := OpenPreview(token, s)
	b, okB := OpenPreview(token, []byte(pv.Sealed))
	if !okA || !okB || !reflect.DeepEqual(a, p) || !reflect.DeepEqual(b, p) {
		t.Errorf("opened %+v / %+v", a, b)
	}
	if AnswerFile(v.Easy.DeviceID) != v.Easy.AnswerFile {
		t.Errorf("answer file %s", AnswerFile(v.Easy.DeviceID))
	}
	if e := (Preview{}).Encode(); e != "e30" {
		t.Errorf("empty preview %s", e)
	}
}

// PreviewJSON is a preview as the shared file writes it (null for none).
type PreviewJSON struct {
	Name   *string
	Device *string
	Sample []string
	Count  int
}

func (w *PreviewJSON) preview() Preview {
	p := Preview{Sample: w.Sample, Count: w.Count}
	if w.Name != nil {
		p.Name = *w.Name
	}
	if w.Device != nil {
		p.Device = *w.Device
	}
	return p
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
			Preview *PreviewJSON
		}
		OpenPreview []struct {
			TokenHex, Sealed string
			Preview          *PreviewJSON
		}
		DeclineMark []struct{ TokenHex, Mark string }
	}
	load(t, "../vectors/links.json", &v)
	for _, c := range v.Hkdf {
		got, err := HKDF(unhex(t, c.SecretHex), unhex(t, c.SaltHex), unhex(t, c.InfoHex), c.Length)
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
		if got := (Invite{c.Kind[0], unhex(t, c.FingerprintHex), unhex(t, c.TokenHex)}).Code(); got != c.Code {
			t.Errorf("invite code %s, want %s", got, c.Code)
		}
	}
	for _, c := range v.ParseInvite {
		got, ok := ParseInvite(c.Text)
		if c.Invite == nil {
			if ok {
				t.Errorf("ParseInvite(%q) = %+v, want none", c.Text, got)
			}
		} else if !ok || string(got.Kind) != c.Invite.Kind || hex.EncodeToString(got.Fingerprint) != c.Invite.FingerprintHex ||
			hex.EncodeToString(got.Token) != c.Invite.TokenHex {
			t.Errorf("ParseInvite(%q) = %+v %v", c.Text, got, ok)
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
			if err != ErrNotOpened {
				t.Errorf("open %d = %q %v, want ErrNotOpened", i, got, err)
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
		got, ok := DecodePreview(c.Text)
		checkPreview(t, c.Text, got, ok, c.Preview)
	}
	for _, c := range v.OpenPreview {
		got, ok := OpenPreview(unhex(t, c.TokenHex), []byte(c.Sealed))
		checkPreview(t, c.Sealed, got, ok, c.Preview)
	}
	for _, c := range v.DeclineMark {
		if string(DeclineMark(unhex(t, c.TokenHex))) != c.Mark {
			t.Error("decline mark")
		}
	}
}

func checkPreview(t *testing.T, in string, got Preview, ok bool, want *PreviewJSON) {
	t.Helper()
	if want == nil {
		if ok {
			t.Errorf("%q gave %+v, want none", in, got)
		}
		return
	}
	if !ok || !reflect.DeepEqual(got, want.preview()) {
		t.Errorf("%q gave %+v %v, want %+v", in, got, ok, want.preview())
	}
}

func TestTakeUTF16(t *testing.T) {
	if takeUTF16("ab😀c", 3) != "ab" || takeUTF16("ab😀c", 4) != "ab😀" || takeUTF16("abc", 9) != "abc" {
		t.Error("takeUTF16")
	}
}

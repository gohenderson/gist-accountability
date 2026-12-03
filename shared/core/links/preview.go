package links

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"strconv"
	"strings"
)

// Before a connection is made, the side showing a code puts a preview of itself where the
// other can read it, encrypted with the code's token, and the other can leave a "not this one"
// mark only the code could make.

// Preview sizes: names in the sample, how long each can be, and how long a name or device is.
const (
	PreviewSample  = 3
	PreviewNameMax = 40
	previewTextMax = 64
)

// Preview is what a connection code says about the side showing it: who (Name, "" if none),
// which device (Device, "" if none) and, for your own devices, a few check-in and task names
// (Sample) and how many there are in all (Count).
type Preview struct {
	Name   string
	Device string
	Sample []string
	Count  int
}

// Encode is a preview as it travels (unpadded URL-safe base64 of compact JSON); the sample and
// count go in only when the sample isn't empty.
func (p Preview) Encode() string {
	var b bytes.Buffer
	b.WriteByte('{')
	field := func(k string, v any) {
		if b.Len() > 1 {
			b.WriteByte(',')
		}
		b.Write(jsonText(k))
		b.WriteByte(':')
		b.Write(jsonText(v))
	}
	if p.Name != "" {
		field("n", p.Name)
	}
	if p.Device != "" {
		field("d", p.Device)
	}
	if len(p.Sample) > 0 {
		field("s", p.Sample)
		field("c", p.Count)
	}
	b.WriteByte('}')
	return base64.RawURLEncoding.EncodeToString(b.Bytes())
}

func jsonText(v any) []byte {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	_ = e.Encode(v)
	return bytes.TrimRight(b.Bytes(), "\n")
}

// DecodePreview reads an encoded preview; names are trimmed and cut short as the Kotlin core
// does. ok is false when it isn't one.
func DecodePreview(text string) (p Preview, ok bool) {
	raw, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(text, "="))
	if err != nil || strings.ContainsAny(text, "\r\n") {
		return Preview{}, false
	}
	var o map[string]json.RawMessage
	if json.Unmarshal(raw, &o) != nil || o == nil {
		return Preview{}, false
	}
	p = Preview{Sample: []string{}}
	text64 := func(k string) string {
		return takeUTF16(strings.TrimFunc(optString(o[k]), IsKotlinSpace), previewTextMax)
	}
	p.Name = text64("n")
	p.Device = text64("d")
	if s, ok := o["s"]; ok {
		var items []json.RawMessage
		if json.Unmarshal(s, &items) == nil {
			for i := 0; i < len(items) && i < PreviewSample; i++ {
				var name string
				if json.Unmarshal(items[i], &name) != nil {
					return Preview{}, false
				}
				p.Sample = append(p.Sample, takeUTF16(name, PreviewNameMax))
			}
		}
	}
	if c, ok := o["c"]; ok {
		p.Count = max(optInt(c), 0)
	}
	return p, true
}

// optString: a JSON string's text, a whole number or true/false as written, "" for anything
// else (org.json's optString).
func optString(m json.RawMessage) string {
	var s string
	if json.Unmarshal(m, &s) == nil {
		return s
	}
	t := strings.TrimSpace(string(m))
	if _, err := strconv.ParseInt(t, 10, 64); err == nil || t == "true" || t == "false" {
		return t
	}
	return ""
}

// optInt: a number (cut to a whole one) or a string holding one; 0 for anything else.
func optInt(m json.RawMessage) int {
	var f float64
	if json.Unmarshal(m, &f) == nil {
		return int(f)
	}
	var s string
	if json.Unmarshal(m, &s) == nil {
		if f, err := strconv.ParseFloat(strings.TrimSpace(s), 64); err == nil {
			return int(f)
		}
	}
	return 0
}

// takeUTF16 is s cut to n UTF-16 units, as Kotlin's take(n) counts (a pair that wouldn't fit
// whole is left out).
func takeUTF16(s string, n int) string {
	units := 0
	for i, r := range s {
		w := 1
		if r >= 0x10000 {
			w = 2
		}
		if units+w > n {
			return s[:i]
		}
		units += w
	}
	return s
}

func handshakeKey(token []byte, what string) []byte {
	return hmacSHA256(token, []byte("gist-invite-"+what))
}

// SealPreview encrypts an encoded preview for whoever has the code with token: base64 of a
// 12-byte nonce, then AES-256-GCM.
func SealPreview(token []byte, encoded string) ([]byte, error) {
	nonce := make([]byte, 12)
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return sealPreview(token, encoded, nonce)
}

func sealPreview(token []byte, encoded string, nonce []byte) ([]byte, error) {
	g, err := gcm(handshakeKey(token, "preview"))
	if err != nil {
		return nil, err
	}
	raw := g.Seal(append([]byte{}, nonce...), nonce, []byte(encoded), nil)
	return []byte(base64.StdEncoding.EncodeToString(raw)), nil
}

// OpenPreview is the preview sealed with token; ok is false when it's another code's, was
// changed, or isn't one.
func OpenPreview(token, sealed []byte) (p Preview, ok bool) {
	raw, err := base64.StdEncoding.DecodeString(string(sealed))
	if err != nil || bytes.ContainsAny(sealed, "\r\n") || len(raw) < 12 {
		return Preview{}, false
	}
	g, err := gcm(handshakeKey(token, "preview"))
	if err != nil {
		return Preview{}, false
	}
	plain, err := g.Open(nil, raw[:12], raw[12:], nil)
	if err != nil {
		return Preview{}, false
	}
	return DecodePreview(string(plain))
}

// DeclineMark is the "not this one" mark for the code with token.
func DeclineMark(token []byte) []byte {
	return []byte(base64.StdEncoding.EncodeToString(handshakeKey(token, "declined")))
}

// AnswerFile is the name of the scanning device's answer in an automatic connection's setup
// folder.
func AnswerFile(deviceID string) string {
	var id []rune
	for _, c := range deviceID {
		if len(id) == 7 {
			break
		}
		switch {
		case c >= 'A' && c <= 'Z':
			id = append(id, c-'A'+'a')
		case c >= 'a' && c <= 'z', c >= '0' && c <= '9':
			id = append(id, c)
		}
	}
	return "answer-" + string(id) + ".json"
}

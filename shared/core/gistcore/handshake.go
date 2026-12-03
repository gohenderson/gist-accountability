package gistcore

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"strconv"
	"strings"
)

// Before a connection is made (android/core Handshake.kt, ConnectPreview.kt): the side showing
// a code puts a preview of itself where the other can read it, encrypted with the code's token,
// and the other can leave a "not this one" mark only the code could make.

// Preview sizes: names in the sample, and how long each can be.
const (
	previewSample  = 3
	previewNameMax = 40
	previewTextMax = 64
)

type preview struct {
	Name   *string  `json:"name"`
	Device *string  `json:"device"`
	Sample []string `json:"sample"`
	Count  int      `json:"count"`
}

func handshakeKey(token []byte, what string) []byte {
	return hmacSHA256(token, []byte("gist-invite-"+what))
}

// AnswerFile is the name of the scanning device's answer, in an automatic connection's setup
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

// EncodePreview is a preview as it travels (unpadded URL-safe base64 of compact JSON).
// sample is a JSON list of names; it and count go in only when the sample isn't empty.
func EncodePreview(name, device string, hasName, hasDevice bool, sample string, count int) (text string, err error) {
	defer guard(&err)
	var s []string
	if sample != "" {
		if err := json.Unmarshal([]byte(sample), &s); err != nil {
			return "", err
		}
	}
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
	if hasName {
		field("n", name)
	}
	if hasDevice {
		field("d", device)
	}
	if len(s) > 0 {
		field("s", s)
		field("c", count)
	}
	b.WriteByte('}')
	return base64.RawURLEncoding.EncodeToString(b.Bytes()), nil
}

func jsonText(v any) []byte {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	_ = e.Encode(v)
	return bytes.TrimRight(b.Bytes(), "\n")
}

// DecodePreview reads an encoded preview as JSON {"name", "device", "sample", "count"}, or ""
// when it isn't one. Names are trimmed and cut short as the Kotlin core does.
func DecodePreview(text string) (p string, err error) {
	defer guard(&err)
	v, ok := decodePreview(text)
	if !ok {
		return "", nil
	}
	return toJSON(v)
}

func decodePreview(text string) (preview, bool) {
	raw, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(text, "="))
	if err != nil || strings.ContainsAny(text, "\r\n") {
		return preview{}, false
	}
	var o map[string]json.RawMessage
	if json.Unmarshal(raw, &o) != nil || o == nil {
		return preview{}, false
	}
	p := preview{Sample: []string{}}
	text64 := func(k string) *string {
		s := strings.TrimFunc(optString(o[k]), isJavaSpace)
		s = takeUTF16(s, previewTextMax)
		if s == "" {
			return nil
		}
		return &s
	}
	p.Name = text64("n")
	p.Device = text64("d")
	if s, ok := o["s"]; ok {
		var items []json.RawMessage
		if json.Unmarshal(s, &items) == nil {
			for i := 0; i < len(items) && i < previewSample; i++ {
				var name string
				if json.Unmarshal(items[i], &name) != nil {
					return preview{}, false
				}
				p.Sample = append(p.Sample, takeUTF16(name, previewNameMax))
			}
		}
	}
	if c, ok := o["c"]; ok {
		p.Count = optInt(c)
	}
	if p.Count < 0 {
		p.Count = 0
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

// SealPreview encrypts an encoded preview for whoever has the code with token: base64 of a
// 12-byte nonce, then AES-256-GCM.
func SealPreview(token []byte, encoded string) (sealed []byte, err error) {
	defer guard(&err)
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

// OpenPreview is the preview sealed with token, as DecodePreview gives it, or "" when it's
// another code's, was changed, or isn't one.
func OpenPreview(token []byte, sealed []byte) (p string, err error) {
	defer guard(&err)
	raw, err := base64.StdEncoding.DecodeString(string(sealed))
	if err != nil || bytes.ContainsAny(sealed, "\r\n") || len(raw) < 12 {
		return "", nil
	}
	g, err := gcm(handshakeKey(token, "preview"))
	if err != nil {
		return "", err
	}
	plain, err := g.Open(nil, raw[:12], raw[12:], nil)
	if err != nil {
		return "", nil
	}
	return DecodePreview(string(plain))
}

// DeclineMark is the "not this one" mark for the code with token.
func DeclineMark(token []byte) []byte {
	return []byte(base64.StdEncoding.EncodeToString(handshakeKey(token, "declined")))
}

package links

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"
	"strconv"
	"strings"
	"unicode"
)

// Invite sizes: a fingerprint of the inviting side's public key, and a one-time token.
const (
	FingerprintSize = 10
	TokenSize       = 10
)

// Invite kinds.
const (
	KindConnection = 'c'
	KindDevices    = 'd'
)

const base32Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

// Invite is passed outside the folder (a QR code to scan, or a text code to type): its kind, a
// fingerprint of the inviting side's public key (so the joiner knows whose hello is real), and
// a one-time token the joiner proves it has. The token never goes in the folder.
type Invite struct {
	Kind        byte
	Fingerprint []byte
	Token       []byte
}

// Code is the text code: letters and digits in groups of 4 ("ABCD-EFGH-…").
func (inv Invite) Code() string {
	raw := Base32(append(append([]byte{1, inv.Kind}, inv.Fingerprint...), inv.Token...))
	var groups []string
	for len(raw) > 4 {
		groups = append(groups, raw[:4])
		raw = raw[4:]
	}
	return strings.Join(append(groups, raw), "-")
}

// QR is what the QR code holds.
func (inv Invite) QR() string { return "GIST:" + strings.ReplaceAll(inv.Code(), "-", "") }

// ParseInvite reads a scanned QR code or a typed code: spaces, dashes and case don't matter,
// and only ASCII letters and digits count. ok is false when it isn't an invite.
func ParseInvite(text string) (inv Invite, ok bool) {
	t := strings.TrimFunc(text, IsKotlinSpace)
	t = strings.TrimPrefix(t, "GIST:")
	t = strings.TrimPrefix(t, "gist:")
	b, err := Unbase32(codeLetters(t))
	if err != nil || len(b) != 2+FingerprintSize+TokenSize || b[0] != 1 || (b[1] != KindConnection && b[1] != KindDevices) {
		return Invite{}, false
	}
	return Invite{b[1], b[2 : 2+FingerprintSize], b[2+FingerprintSize:]}, true
}

// codeLetters is text's ASCII letters (in capitals) and digits, in order: what a typed code is.
func codeLetters(text string) string {
	var out strings.Builder
	for _, c := range text {
		switch {
		case c >= 'a' && c <= 'z':
			out.WriteRune(c - 'a' + 'A')
		case c >= 'A' && c <= 'Z', c >= '0' && c <= '9':
			out.WriteRune(c)
		}
	}
	return out.String()
}

// IsKotlinSpace is what Kotlin's trim() takes off (Char.isWhitespace): space separators, line
// and paragraph separators, and the ASCII white space controls.
func IsKotlinSpace(r rune) bool {
	return unicode.In(r, unicode.Zs, unicode.Zl, unicode.Zp) || (r >= '\t' && r <= '\r') || (r >= 0x1c && r <= 0x1f)
}

// Fingerprint is the first bytes of SHA-256 of a public key (as its base64 text).
func Fingerprint(publicKey string) []byte {
	d := sha256.Sum256([]byte(publicKey))
	return d[:FingerprintSize]
}

// NewToken is a new invite token.
func NewToken() ([]byte, error) {
	token := make([]byte, TokenSize)
	_, err := rand.Read(token)
	return token, err
}

// JoinProof proves the side with publicKey joining scope (a connection or devices id) at
// joinedAt (ms) had the invite's token.
func JoinProof(token []byte, scope, side, publicKey string, joinedAt int64) string {
	msg := "gist-join|" + scope + "|" + side + "|" + publicKey + "|" + strconv.FormatInt(joinedAt, 10)
	return base64.StdEncoding.EncodeToString(hmacSHA256(token, []byte(msg)))
}

// Base32 is RFC 4648 base32 without padding.
func Base32(b []byte) string {
	var out strings.Builder
	buffer, bits := 0, 0
	for _, x := range b {
		buffer = (buffer<<8 | int(x)) & 0xffff
		bits += 8
		for bits >= 5 {
			out.WriteByte(base32Alphabet[(buffer>>(bits-5))&31])
			bits -= 5
		}
	}
	if bits > 0 {
		out.WriteByte(base32Alphabet[(buffer<<(5-bits))&31])
	}
	return out.String()
}

// Unbase32 reads Base32's text (capitals only); leftover bits are dropped.
func Unbase32(text string) ([]byte, error) {
	out := []byte{}
	buffer, bits := 0, 0
	for _, ch := range text {
		v := strings.IndexRune(base32Alphabet, ch)
		if v < 0 {
			return nil, fmt.Errorf("not base32: %q", ch)
		}
		buffer = (buffer<<5 | v) & 0xffff
		bits += 5
		if bits >= 8 {
			out = append(out, byte(buffer>>(bits-8)))
			bits -= 8
		}
	}
	return out, nil
}

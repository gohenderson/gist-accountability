package gistcore

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"sort"
	"strconv"
	"strings"
	"unicode"
)

// Connections' keys, encryption and invites (android/core LinkCore.kt). Keys are base64:
// public X.509 (PKIX), private PKCS#8, on P-256. A connection's key is ECDH then HKDF-SHA256.
// Sealed files are "GIST1", a 12-byte nonce, then AES-256-GCM with the file's label as
// additional data, so a file moved elsewhere doesn't open.

const sealMagic = "GIST1"

// FingerprintSize and TokenSize: an invite's fingerprint of the inviting side's key, and its
// one-time token.
const (
	FingerprintSize = 10
	TokenSize       = 10
)

const base32Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

// NewKeyPair is a new key pair, as JSON {"public": …, "private": …}.
func NewKeyPair() (pair string, err error) {
	defer guard(&err)
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return "", err
	}
	pub, err := x509.MarshalPKIXPublicKey(&k.PublicKey)
	if err != nil {
		return "", err
	}
	priv, err := x509.MarshalPKCS8PrivateKey(k)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]string{
		"public":  base64.StdEncoding.EncodeToString(pub),
		"private": base64.StdEncoding.EncodeToString(priv),
	})
}

func publicKey(s string) (*ecdsa.PublicKey, error) {
	der, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		return nil, err
	}
	k, err := x509.ParsePKIXPublicKey(der)
	if err != nil {
		return nil, err
	}
	ec, ok := k.(*ecdsa.PublicKey)
	if !ok {
		return nil, errors.New("not an EC public key")
	}
	return ec, nil
}

func privateKey(s string) (*ecdsa.PrivateKey, error) {
	der, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		return nil, err
	}
	k, err := x509.ParsePKCS8PrivateKey(der)
	if err != nil {
		return nil, err
	}
	ec, ok := k.(*ecdsa.PrivateKey)
	if !ok {
		return nil, errors.New("not an EC private key")
	}
	return ec, nil
}

// CheckKeyPair returns an error unless private is the private key for public.
func CheckKeyPair(public, private string) (err error) {
	defer guard(&err)
	pub, err := publicKey(public)
	if err != nil {
		return err
	}
	priv, err := privateKey(private)
	if err != nil {
		return err
	}
	if !priv.PublicKey.Equal(pub) {
		return errors.New("the keys aren't a pair")
	}
	return nil
}

// SharedKey is a connection's key: the same on both sides (my private and their public, or
// their private and my public).
func SharedKey(myPrivate, theirPublic, linkID string) (key []byte, err error) {
	defer guard(&err)
	priv, err := privateKey(myPrivate)
	if err != nil {
		return nil, err
	}
	pub, err := publicKey(theirPublic)
	if err != nil {
		return nil, err
	}
	a, err := priv.ECDH()
	if err != nil {
		return nil, err
	}
	b, err := pub.ECDH()
	if err != nil {
		return nil, err
	}
	secret, err := a.ECDH(b)
	if err != nil {
		return nil, err
	}
	return hkdf(secret, []byte(linkID), []byte("gist-link v1"), 32), nil
}

// Hkdf is HKDF-SHA256 (RFC 5869).
func Hkdf(secret, salt, info []byte, length int) (out []byte, err error) {
	defer guard(&err)
	if length < 0 || length > 255*sha256.Size {
		return nil, fmt.Errorf("not a length: %d", length)
	}
	return hkdf(secret, salt, info, length), nil
}

func hkdf(secret, salt, info []byte, length int) []byte {
	prk := hmacSHA256(salt, secret)
	var out, t []byte
	for i := byte(1); len(out) < length; i++ {
		m := hmac.New(sha256.New, prk)
		m.Write(t)
		m.Write(info)
		m.Write([]byte{i})
		t = m.Sum(nil)
		out = append(out, t...)
	}
	return out[:length]
}

func hmacSHA256(key, data []byte) []byte {
	var h func() hash.Hash = sha256.New
	m := hmac.New(h, key)
	m.Write(data)
	return m.Sum(nil)
}

// PairCode is "4F7A-91C2": both phones show the same code when nobody swapped a key.
func PairCode(keyA, keyB string) string {
	keys := []string{keyA, keyB}
	sort.Strings(keys)
	d := sha256.Sum256([]byte(strings.Join(keys, "|")))
	h := strings.ToUpper(hex.EncodeToString(d[:4]))
	return h[:4] + "-" + h[4:]
}

// Seal encrypts plain for a file; label (where it's written) must match to open it.
func Seal(key []byte, label string, plain []byte) (sealed []byte, err error) {
	defer guard(&err)
	nonce := make([]byte, 12)
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return seal(key, label, plain, nonce)
}

// seal with a given nonce: only for tests (shared/sync), never twice with one key.
func seal(key []byte, label string, plain, nonce []byte) ([]byte, error) {
	g, err := gcm(key)
	if err != nil {
		return nil, err
	}
	out := append([]byte(sealMagic), nonce...)
	return g.Seal(out, nonce, plain, []byte(label)), nil
}

// Open is the plain text of a sealed file, or an error when it isn't ours, was changed, or was
// moved from elsewhere.
func Open(key []byte, label string, sealed []byte) (plain []byte, err error) {
	defer guard(&err)
	m := len(sealMagic)
	if len(sealed) <= m+12+16 || string(sealed[:m]) != sealMagic {
		return nil, errors.New("not a sealed file")
	}
	g, err := gcm(key)
	if err != nil {
		return nil, err
	}
	return g.Open(nil, sealed[m:m+12], sealed[m+12:], []byte(label))
}

func gcm(key []byte) (cipher.AEAD, error) {
	b, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(b)
}

// Fingerprint is the first bytes of SHA-256 of a public key (as its base64 text).
func Fingerprint(publicKey string) []byte {
	d := sha256.Sum256([]byte(publicKey))
	return d[:FingerprintSize]
}

// NewToken is a new invite token.
func NewToken() (token []byte, err error) {
	defer guard(&err)
	token = make([]byte, TokenSize)
	_, err = rand.Read(token)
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
func Unbase32(text string) (b []byte, err error) {
	defer guard(&err)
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

// InviteCode is an invite's text code: 36 letters and digits in groups of 4 ("ABCD-EFGH-…").
// kind is "c" (a connection) or "d" (your devices); other kinds make codes ParseInvite refuses.
// The QR code holds "GIST:" and the code without dashes.
func InviteCode(kind string, fingerprint, token []byte) (code string, err error) {
	defer guard(&err)
	if len(kind) != 1 {
		return "", fmt.Errorf("not an invite kind: %q", kind)
	}
	raw := Base32(append(append([]byte{1, kind[0]}, fingerprint...), token...))
	var groups []string
	for len(raw) > 4 {
		groups = append(groups, raw[:4])
		raw = raw[4:]
	}
	return strings.Join(append(groups, raw), "-"), nil
}

type invite struct {
	Kind        string `json:"kind"`
	Fingerprint []byte `json:"fingerprint"`
	Token       []byte `json:"token"`
}

// ParseInvite reads a scanned QR code or a typed code (spaces, dashes and case don't matter;
// only ASCII letters and digits count) as JSON {"kind", "fingerprint", "token"} (the bytes in
// base64), or "" when it isn't an invite.
func ParseInvite(text string) (inv string, err error) {
	defer guard(&err)
	t := strings.TrimFunc(text, isJavaSpace)
	t = strings.TrimPrefix(t, "GIST:")
	t = strings.TrimPrefix(t, "gist:")
	raw := codeLetters(t)
	b, err := Unbase32(raw)
	if err != nil || len(b) != 2+FingerprintSize+TokenSize || b[0] != 1 || (b[1] != 'c' && b[1] != 'd') {
		return "", nil
	}
	return toJSON(invite{string(rune(b[1])), b[2 : 2+FingerprintSize], b[2+FingerprintSize:]})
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

// isJavaSpace is what Kotlin's trim() takes off (Char.isWhitespace): space separators, line and
// paragraph separators, and the ASCII white space controls.
func isJavaSpace(r rune) bool {
	return unicode.In(r, unicode.Zs, unicode.Zl, unicode.Zp) || (r >= '\t' && r <= '\r') || (r >= 0x1c && r <= 0x1f)
}

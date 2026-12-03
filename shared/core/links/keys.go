// Package links is how two copies of Gist connect and keep a connection private (android/core
// LinkCore.kt, Handshake.kt, ConnectPreview.kt): key pairs, the connection's key, sealed
// files, invite codes and join proofs, and the preview each side sees before connecting.
//
// Keys are base64 text: public X.509 (PKIX), private PKCS#8, on P-256. A connection's key is
// ECDH then HKDF-SHA256 with the connection's id. Sealed files are "GIST1", a 12-byte nonce,
// then AES-256-GCM with the file's label as additional data, so a file moved elsewhere doesn't
// open.
package links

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
	"sort"
	"strings"
)

const sealMagic = "GIST1"

// KeyPair is one side's keys, as base64 text.
type KeyPair struct {
	Public  string `json:"public"`
	Private string `json:"private"`
}

// NewKeyPair is a new P-256 key pair.
func NewKeyPair() (KeyPair, error) {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return KeyPair{}, err
	}
	pub, err := x509.MarshalPKIXPublicKey(&k.PublicKey)
	if err != nil {
		return KeyPair{}, err
	}
	priv, err := x509.MarshalPKCS8PrivateKey(k)
	if err != nil {
		return KeyPair{}, err
	}
	return KeyPair{base64.StdEncoding.EncodeToString(pub), base64.StdEncoding.EncodeToString(priv)}, nil
}

// Check returns an error unless Private is the private key for Public.
func (k KeyPair) Check() error {
	pub, err := publicKey(k.Public)
	if err != nil {
		return err
	}
	priv, err := privateKey(k.Private)
	if err != nil {
		return err
	}
	if !priv.PublicKey.Equal(pub) {
		return errors.New("the keys aren't a pair")
	}
	return nil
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

// SharedKey is a connection's key: the same on both sides (my private and their public, or
// their private and my public).
func SharedKey(myPrivate, theirPublic, linkID string) ([]byte, error) {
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
	return HKDF(secret, []byte(linkID), []byte("gist-link v1"), 32)
}

// HKDF is HKDF-SHA256 (RFC 5869); no salt means HashLen zeros.
func HKDF(secret, salt, info []byte, length int) ([]byte, error) {
	if length < 0 || length > 255*sha256.Size {
		return nil, fmt.Errorf("not a length: %d", length)
	}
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
	return out[:length], nil
}

func hmacSHA256(key, data []byte) []byte {
	m := hmac.New(sha256.New, key)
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
func Seal(key []byte, label string, plain []byte) ([]byte, error) {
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

// ErrNotOpened: a sealed file isn't ours, was changed, or was moved from elsewhere.
var ErrNotOpened = errors.New("not opened")

// Open is the plain text of a sealed file, or ErrNotOpened.
func Open(key []byte, label string, sealed []byte) ([]byte, error) {
	m := len(sealMagic)
	if len(sealed) <= m+12+16 || string(sealed[:m]) != sealMagic {
		return nil, ErrNotOpened
	}
	g, err := gcm(key)
	if err != nil {
		return nil, err
	}
	plain, err := g.Open(nil, sealed[m:m+12], sealed[m+12:], []byte(label))
	if err != nil {
		return nil, ErrNotOpened
	}
	return plain, nil
}

func gcm(key []byte) (cipher.AEAD, error) {
	b, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(b)
}

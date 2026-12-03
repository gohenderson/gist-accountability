package gistcore

import (
	"encoding/json"
	"errors"

	"gist.dev/core/links"
)

// Connections' keys, sealed files, invites and previews (see package links).

// NewKeyPair is a new key pair, as JSON {"public", "private"}.
func NewKeyPair() (pair string, err error) {
	defer guard(&err)
	k, err := links.NewKeyPair()
	if err != nil {
		return "", err
	}
	return toJSON(k)
}

// CheckKeyPair returns an error unless private is the private key for public.
func CheckKeyPair(public, private string) (err error) {
	defer guard(&err)
	return links.KeyPair{Public: public, Private: private}.Check()
}

// SharedKey is a connection's key.
func SharedKey(myPrivate, theirPublic, linkID string) (key []byte, err error) {
	defer guard(&err)
	return links.SharedKey(myPrivate, theirPublic, linkID)
}

// Hkdf is HKDF-SHA256.
func Hkdf(secret, salt, info []byte, length int) (out []byte, err error) {
	defer guard(&err)
	return links.HKDF(secret, salt, info, length)
}

// PairCode is the code both phones show.
func PairCode(keyA, keyB string) string { return links.PairCode(keyA, keyB) }

// Seal encrypts plain for a file at label.
func Seal(key []byte, label string, plain []byte) (sealed []byte, err error) {
	defer guard(&err)
	return links.Seal(key, label, plain)
}

// Open is a sealed file's plain text; an error when it doesn't open.
func Open(key []byte, label string, sealed []byte) (plain []byte, err error) {
	defer guard(&err)
	return links.Open(key, label, sealed)
}

// Fingerprint is an invite's fingerprint of a public key.
func Fingerprint(publicKey string) []byte { return links.Fingerprint(publicKey) }

// NewToken is a new invite token.
func NewToken() (token []byte, err error) {
	defer guard(&err)
	return links.NewToken()
}

// JoinProof proves a joiner had an invite's token.
func JoinProof(token []byte, scope, side, publicKey string, joinedAt int64) string {
	return links.JoinProof(token, scope, side, publicKey, joinedAt)
}

// Base32 is base32 without padding.
func Base32(b []byte) string { return links.Base32(b) }

// Unbase32 reads Base32's text.
func Unbase32(text string) (b []byte, err error) {
	defer guard(&err)
	return links.Unbase32(text)
}

// InviteCode is an invite's text code; kind is one letter ("c" a connection, "d" your devices).
func InviteCode(kind string, fingerprint, token []byte) (code string, err error) {
	defer guard(&err)
	if len(kind) != 1 {
		return "", errors.New("invalid: an invite kind is one letter")
	}
	return links.Invite{Kind: kind[0], Fingerprint: fingerprint, Token: token}.Code(), nil
}

type inviteJSON struct {
	Kind        string `json:"kind"`
	Fingerprint []byte `json:"fingerprint"`
	Token       []byte `json:"token"`
}

// ParseInvite reads a scanned or typed code as JSON {"kind", "fingerprint", "token"} (bytes in
// base64), or "" when it isn't an invite.
func ParseInvite(text string) (invite string, err error) {
	defer guard(&err)
	inv, ok := links.ParseInvite(text)
	if !ok {
		return "", nil
	}
	return toJSON(inviteJSON{string(rune(inv.Kind)), inv.Fingerprint, inv.Token})
}

// AnswerFile is an automatic connection's answer file name.
func AnswerFile(deviceID string) string { return links.AnswerFile(deviceID) }

// previewJSON is a preview as it crosses: {"name": null or text, "device": null or text,
// "sample": [names], "count": n}.
type previewJSON struct {
	Name   *string  `json:"name"`
	Device *string  `json:"device"`
	Sample []string `json:"sample"`
	Count  int      `json:"count"`
}

func toPreviewJSON(p links.Preview) previewJSON {
	j := previewJSON{Sample: p.Sample, Count: p.Count}
	if j.Sample == nil {
		j.Sample = []string{}
	}
	if p.Name != "" {
		j.Name = &p.Name
	}
	if p.Device != "" {
		j.Device = &p.Device
	}
	return j
}

// EncodePreview is a preview (JSON, as DecodePreview gives it) as it travels.
func EncodePreview(preview string) (text string, err error) {
	defer guard(&err)
	var j previewJSON
	if err := json.Unmarshal([]byte(preview), &j); err != nil {
		return "", errors.New("invalid: not a preview")
	}
	p := links.Preview{Sample: j.Sample, Count: j.Count}
	if j.Name != nil {
		p.Name = *j.Name
	}
	if j.Device != nil {
		p.Device = *j.Device
	}
	return p.Encode(), nil
}

// DecodePreview reads an encoded preview as JSON, or "" when it isn't one.
func DecodePreview(text string) (preview string, err error) {
	defer guard(&err)
	p, ok := links.DecodePreview(text)
	if !ok {
		return "", nil
	}
	return toJSON(toPreviewJSON(p))
}

// SealPreview encrypts an encoded preview for whoever has the code with token.
func SealPreview(token []byte, encoded string) (sealed []byte, err error) {
	defer guard(&err)
	return links.SealPreview(token, encoded)
}

// OpenPreview is the preview sealed with token, as DecodePreview gives it, or "".
func OpenPreview(token, sealed []byte) (preview string, err error) {
	defer guard(&err)
	p, ok := links.OpenPreview(token, sealed)
	if !ok {
		return "", nil
	}
	return toJSON(toPreviewJSON(p))
}

// DeclineMark is the "not this one" mark for the code with token.
func DeclineMark(token []byte) []byte { return links.DeclineMark(token) }

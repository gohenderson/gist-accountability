// Package easyconnect is the codes and names of automatic connections (android/core
// EasyConnect.kt): the code one device shows and the other scans, and the Syncthing names both
// sides work out from it. The app calls these "automatic connections"; Easy Connect is only
// their name inside Gist.
package easyconnect

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"regexp"
	"strings"

	"gist.dev/core/links"
)

// Prefix starts every automatic connection code.
const Prefix = "GISTEC1:"

var folderPattern = regexp.MustCompile(`^[A-Za-z0-9-]{1,64}$`)

// nameMax is how long a person's name in a code can be (UTF-16 units, as Kotlin counts).
const nameMax = 64

// Code is what an automatic connection's QR code holds: the invite, the showing device's
// Syncthing ID, the folder to share, and (a person's code) their name ("" when none).
type Code struct {
	Invite   links.Invite
	DeviceID string
	FolderID string
	Name     string
}

// QR is the code's text: "GISTEC1:" invite ":" device ":" folder, then ":" and the name in
// unpadded URL-safe base64 when there is one.
func (c Code) QR() string {
	s := Prefix + strings.ReplaceAll(c.Invite.Code(), "-", "") + ":" + strings.ReplaceAll(c.DeviceID, "-", "") + ":" + c.FolderID
	if c.Name != "" {
		s += ":" + base64.RawURLEncoding.EncodeToString([]byte(c.Name))
	}
	return s
}

// ParseCode reads a scanned code (the prefix in any case, white space around it); ok is false
// when it isn't one.
func ParseCode(text string) (c Code, ok bool) {
	t := strings.TrimFunc(text, links.IsKotlinSpace)
	if len(t) < len(Prefix) || asciiUpper(t[:len(Prefix)]) != Prefix {
		return Code{}, false
	}
	parts := strings.Split(t[len(Prefix):], ":")
	if len(parts) < 3 || len(parts) > 4 {
		return Code{}, false
	}
	inv, ok := links.ParseInvite(parts[0])
	if !ok {
		return Code{}, false
	}
	id, ok := DeviceID(parts[1])
	if !ok || !folderPattern.MatchString(parts[2]) {
		return Code{}, false
	}
	c = Code{Invite: inv, DeviceID: id, FolderID: parts[2]}
	if len(parts) == 4 {
		raw, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(parts[3], "="))
		if err != nil || strings.ContainsAny(parts[3], "\r\n") {
			return Code{}, false
		}
		c.Name = takeUTF16(strings.TrimFunc(strings.ToValidUTF8(string(raw), "�"), links.IsKotlinSpace), nameMax)
	}
	return c, true
}

func asciiUpper(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'a' && c <= 'z' {
			b[i] = c - 'a' + 'A'
		}
	}
	return string(b)
}

// DeviceID is a Syncthing device ID in its usual form (8 groups of 7), from any spacing or
// case (only ASCII letters and digits count); ok is false when it isn't one.
func DeviceID(raw string) (id string, ok bool) {
	var s []byte
	for _, c := range []byte(raw) {
		switch {
		case c >= 'a' && c <= 'z':
			s = append(s, c-'a'+'A')
		case c >= 'A' && c <= 'Z', c >= '0' && c <= '9':
			s = append(s, c)
		}
	}
	if len(s) != 56 {
		return "", false
	}
	for _, c := range s {
		if !(c >= 'A' && c <= 'Z' || c >= '2' && c <= '7') {
			return "", false
		}
	}
	groups := make([]string, 8)
	for i := range groups {
		groups[i] = string(s[i*7 : i*7+7])
	}
	return strings.Join(groups, "-"), true
}

// Tag is the name a device scanning the invite with token gives its Syncthing, so the device
// that showed it can tell it apart.
func Tag(token []byte) string {
	m := hmac.New(sha256.New, token)
	m.Write([]byte("gist-easy-connect"))
	return "gist-ec-" + strings.ToLower(links.Base32(m.Sum(nil))[:12])
}

// FolderID is the Syncthing folder id for My devices of group groupID.
func FolderID(groupID string) string { return "gist-devices-" + idPart(groupID) }

// LinkFolderID is the Syncthing folder id for connection linkID's folder.
func LinkFolderID(linkID string) string { return "gist-link-" + idPart(linkID) }

// SetupID is the setup folder's Syncthing id for the code going by tag.
func SetupID(tag string) string { return "gist-hs-" + strings.TrimPrefix(tag, "gist-ec-") }

// DevicesLabel is the label Syncthing shows for My devices of profile profileName.
func DevicesLabel(profileName string) string { return "Gist · My devices (" + profileName + ")" }

// idPart is id's ASCII letters and digits, at most 40.
func idPart(id string) string {
	var b strings.Builder
	for _, c := range []byte(id) {
		if b.Len() == 40 {
			break
		}
		if c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' {
			b.WriteByte(c)
		}
	}
	return b.String()
}

// takeUTF16 is s cut to n UTF-16 units, as Kotlin's take(n) counts.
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

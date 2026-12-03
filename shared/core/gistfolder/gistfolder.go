// Package gistfolder is the names in the Gist folder (android/core GistFolder.kt): each
// profile's folder ("Personal - 7xq2") and the names made safe for folders.
package gistfolder

import (
	"crypto/sha256"
	"strings"
)

// The folders inside a profile's folder.
const (
	Devices = "My devices"
	People  = "People"
)

const codeAlphabet = "abcdefghijkmnpqrstuvwxyz23456789" // no l, o, 0 or 1 to mix up

// Code is length (at most 32) lowercase letters and digits from profile id, always the same
// for it.
func Code(id string, length int) string {
	h := sha256.Sum256([]byte("gist-profile:" + id))
	length = min(max(length, 0), len(h))
	out := make([]byte, length)
	for i := range out {
		out[i] = codeAlphabet[int(h[i])%len(codeAlphabet)]
	}
	return string(out)
}

// SafeName is a name as a folder name: ASCII letters and digits, spaces, dots, dashes and
// underscores (anything else becomes a space), spaces run together, no leading dot, dash or
// underscore, at most 40 characters.
func SafeName(name string) string {
	var b strings.Builder
	space := false
	for _, c := range name {
		ok := c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || strings.ContainsRune("._-", c)
		if !ok {
			// Kotlin maps each UTF-16 unit; a run of spaces is one space either way.
			if !space {
				b.WriteByte(' ')
			}
			space = true
			continue
		}
		b.WriteRune(c)
		space = false
	}
	s := strings.Trim(b.String(), " ")
	s = strings.TrimLeft(s, "._- ")
	if len(s) > 40 {
		s = s[:40]
	}
	return strings.Trim(s, " ")
}

// FolderName is a profile's folder name: its name made safe ("Profile" if nothing's left) and
// the shortest code from its id (4, 6, 8 or 12 characters, else 16) that no other profile's
// folder (taken, any case) has.
func FolderName(id, profileName string, taken []string) string {
	base := SafeName(profileName)
	if base == "" {
		base = "Profile"
	}
	others := map[string]bool{}
	for _, t := range taken {
		others[strings.ToLower(t)] = true
	}
	for _, n := range []int{4, 6, 8, 12} {
		name := base + " - " + Code(id, n)
		if !others[strings.ToLower(name)] {
			return name
		}
	}
	return base + " - " + Code(id, 16)
}

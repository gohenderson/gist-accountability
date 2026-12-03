// Package gistcore is Gist's core in Go: the app's rules, written once for Android and the
// iPhone. Both apps call it in their own process, through gomobile, in the same library as
// Gist's Syncthing bridge (shared/syncthing/gistsync), so there's one Go runtime.
//
// Pieces move here one at a time from Android's Kotlin core (android/core). Each piece is
// checked against the shared test files in shared/core/vectors, which the Kotlin and Swift
// cores check too. See shared/core/README.md.
//
// gomobile passes strings, numbers, bools and []byte; lists and records cross as JSON text.
// Every call recovers from a panic and returns it as an error, so a bug here can't end the app.
package gistcore

import (
	"encoding/json"
	"fmt"
)

// Version is the core's version: it changes when a call is added or changes.
func Version() string { return "2" }

// guard turns a panic in a call into its error.
func guard(err *error) {
	if r := recover(); r != nil {
		*err = fmt.Errorf("gistcore: %v", r)
	}
}

func toJSON(v any) (string, error) {
	b, err := json.Marshal(v)
	return string(b), err
}

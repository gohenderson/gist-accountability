// Package gistcore is the gomobile facade over Gist's Go core: the calls the Android and iPhone
// apps make, in the same library as Gist's Syncthing bridge (shared/syncthing/gistsync), so
// there's one Go runtime. Gist's rules live in the domain packages (days, links, …), which are
// plain Go and know nothing about gomobile; this package only converts. See
// shared/core/CONTRACT.md.
//
// gomobile passes strings, int, int64, bool, []byte and errors; records and lists cross as JSON
// text. "None" is "" (gomobile has no optional strings). Every call recovers from a panic and
// returns it as an error, so a bug in the core can't end the app.
package gistcore

import (
	"encoding/json"
	"fmt"

	_ "gist.dev/core/androidpidfd" // first: keeps Android 10 and 11 from ending the app (see the package)
)

// Version is the contract's version: it changes when a call is added or changes.
func Version() string { return "11" }

// guard turns a panic in a call into its error.
func guard(err *error) {
	if r := recover(); r != nil {
		*err = fmt.Errorf("internal: %v", r)
	}
}

func toJSON(v any) (string, error) {
	b, err := json.Marshal(v)
	return string(b), err
}

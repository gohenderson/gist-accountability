//go:build linux

package androidpidfd

import (
	"errors"
	_ "os" // initialized first: its own variable initialization sets the check
	"runtime"
	_ "unsafe" // for linkname
)

//go:linkname checkPidfdOnce os.checkPidfdOnce
var checkPidfdOnce func() error

func init() {
	if runtime.GOOS == "android" {
		Disable()
	}
}

// Disable makes os treat pidfds as unsupported from now on.
func Disable() {
	checkPidfdOnce = func() error { return errors.ErrUnsupported }
}

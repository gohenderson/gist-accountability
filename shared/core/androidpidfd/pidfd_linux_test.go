//go:build linux

package androidpidfd

import (
	"os/exec"
	"testing"
)

// With pidfds off, os still starts and waits for processes (by process ID).
func TestProcessesWorkWithoutPidfds(t *testing.T) {
	Disable()
	if err := checkPidfdOnce(); err == nil {
		t.Fatal("the check still says pidfds work")
	}
	out, err := exec.Command("sh", "-c", "echo ok").Output()
	if err != nil || string(out) != "ok\n" {
		t.Fatalf("got %q, %v", out, err)
	}
}

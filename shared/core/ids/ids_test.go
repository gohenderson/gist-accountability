package ids

import (
	"regexp"
	"testing"
)

func TestNew(t *testing.T) {
	seen := map[string]bool{}
	for i := 0; i < 100; i++ {
		id, err := New()
		if err != nil || !regexp.MustCompile(`^[0-9a-f]{8}$`).MatchString(id) {
			t.Fatalf("New() = %q, %v", id, err)
		}
		seen[id] = true
	}
	if len(seen) < 99 {
		t.Error("ids repeat")
	}
}

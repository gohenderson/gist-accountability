package gistfolder

import (
	"encoding/json"
	"os"
	"testing"
)

func TestGistFolderVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/codes.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		FolderCode []struct {
			ID     string `json:"id"`
			Length int
			Code   string
		}
		SafeName   []struct{ Name, Safe string }
		FolderName []struct {
			ID     string `json:"id"`
			Name   string
			Taken  []string
			Folder string
		}
	}
	if err := json.Unmarshal(b, &v); err != nil || len(v.FolderCode) == 0 || len(v.SafeName) == 0 || len(v.FolderName) == 0 {
		t.Fatal("no vectors", err)
	}
	for _, c := range v.FolderCode {
		if got := Code(c.ID, c.Length); got != c.Code {
			t.Errorf("Code(%q, %d) = %s, want %s", c.ID, c.Length, got, c.Code)
		}
	}
	for _, c := range v.SafeName {
		if got := SafeName(c.Name); got != c.Safe {
			t.Errorf("SafeName(%q) = %q, want %q", c.Name, got, c.Safe)
		}
	}
	for _, c := range v.FolderName {
		if got := FolderName(c.ID, c.Name, c.Taken); got != c.Folder {
			t.Errorf("FolderName(%q, %q, %v) = %q, want %q", c.ID, c.Name, c.Taken, got, c.Folder)
		}
	}
	if len(Code("x", 99)) != 32 || Code("x", -1) != "" {
		t.Error("Code's length isn't kept in range")
	}
}

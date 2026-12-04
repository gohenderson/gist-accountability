package grouping

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

func ids(items []Item) []string {
	out := []string{}
	for _, it := range items {
		out = append(out, it.ID)
	}
	return out
}

func TestVectors(t *testing.T) {
	b, err := os.ReadFile("../vectors/numbers.json")
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		Grouping struct {
			Items []Item
			Sorts []struct {
				How string
				IDs []string `json:"ids"`
			}
			ByCategory []struct {
				Order  []string
				Groups []struct {
					Name  string
					Items []string
				}
			}
			Categories []string
			Keys       []struct{ Category, Key string }
			MoveGroup  []struct {
				Shown    []string
				From, To int
				Keys     []string
			}
			ReorderWithin []struct {
				All, Group []string
				From, To   int
				Order      []string
			}
			AllFolded []struct {
				Groups, Folded []string
				All            bool
			}
			Compare []struct {
				A, B string
				Sign int
			}
		}
	}
	if err := json.Unmarshal(b, &f); err != nil {
		t.Fatal(err)
	}
	v := f.Grouping
	if len(v.Items) == 0 || len(v.Sorts) == 0 || len(v.ByCategory) == 0 || len(v.Compare) == 0 {
		t.Fatal("no vectors")
	}
	for _, c := range v.Sorts {
		if got := ids(Sort(v.Items, c.How)); !reflect.DeepEqual(got, c.IDs) {
			t.Errorf("Sort(%s) = %v, want %v", c.How, got, c.IDs)
		}
	}
	for _, c := range v.ByCategory {
		got := ByCategory(v.Items, c.Order)
		if len(got) != len(c.Groups) {
			t.Fatalf("ByCategory(%v) = %+v", c.Order, got)
		}
		for i, g := range got {
			if g.Name != c.Groups[i].Name || !reflect.DeepEqual(ids(g.Items), c.Groups[i].Items) {
				t.Errorf("ByCategory(%v)[%d] = %s %v, want %+v", c.Order, i, g.Name, ids(g.Items), c.Groups[i])
			}
		}
	}
	if got := Categories(v.Items); !reflect.DeepEqual(got, v.Categories) {
		t.Errorf("Categories = %v, want %v", got, v.Categories)
	}
	for _, c := range v.Keys {
		if got := Key(c.Category); got != c.Key {
			t.Errorf("Key(%q) = %q, want %q", c.Category, got, c.Key)
		}
	}
	for _, c := range v.MoveGroup {
		if got := MoveGroup(c.Shown, c.From, c.To); !reflect.DeepEqual(got, c.Keys) {
			t.Errorf("MoveGroup(%d, %d) = %v, want %v", c.From, c.To, got, c.Keys)
		}
	}
	for _, c := range v.ReorderWithin {
		if got := ReorderWithin(c.All, c.Group, c.From, c.To); !reflect.DeepEqual(got, c.Order) {
			t.Errorf("ReorderWithin(%v, %d, %d) = %v, want %v", c.Group, c.From, c.To, got, c.Order)
		}
	}
	for _, c := range v.AllFolded {
		if AllFolded(c.Groups, c.Folded) != c.All {
			t.Errorf("AllFolded(%v, %v)", c.Groups, c.Folded)
		}
	}
	sign := func(n int) int {
		switch {
		case n < 0:
			return -1
		case n > 0:
			return 1
		}
		return 0
	}
	for _, c := range v.Compare {
		if got := sign(CompareFold(c.A, c.B)); got != c.Sign {
			t.Errorf("CompareFold(%q, %q) = %d, want %d", c.A, c.B, got, c.Sign)
		}
	}
}

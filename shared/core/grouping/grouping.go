// Package grouping is how the start page lists check-ins (android/core Grouping.kt): sorted
// one of four ways, under a heading per category or not, with the order you drag them into.
// Names compare as Java's String.CASE_INSENSITIVE_ORDER does and categories are keyed as
// Kotlin's lowercase() makes them, so orders and keys saved by either core agree.
package grouping

import (
	"sort"
	"strings"
	"unicode"
	"unicode/utf16"

	"gist.dev/core/links"
)

// Ways to sort.
const (
	Custom    = "custom"    // my order: as dragged
	Next      = "next"      // soonest ring first
	Attention = "attention" // lowest on-track score first
	Name      = "name"      // name, A–Z
)

// Other is the heading for check-ins without a category.
const Other = "Other"

// Item is a check-in as grouping sees it: its id, name and category, its next ring (ms; nil
// when it won't ring at a set time) and its score (nil when nothing's logged).
type Item struct {
	ID       string   `json:"id"`
	Name     string   `json:"name"`
	Category string   `json:"category"`
	Next     *int64   `json:"next"`
	Score    *float64 `json:"score"`
}

// Sort is items (in your order) sorted how; items without a next ring or score go last, and
// ties keep your order.
func Sort(items []Item, how string) []Item {
	out := append([]Item{}, items...)
	switch how {
	case Next:
		sort.SliceStable(out, func(i, j int) bool { return lessNil(out[i].Next, out[j].Next) })
	case Attention:
		sort.SliceStable(out, func(i, j int) bool { return lessNil(out[i].Score, out[j].Score) })
	case Name:
		sort.SliceStable(out, func(i, j int) bool { return CompareFold(Trim(out[i].Name), Trim(out[j].Name)) < 0 })
	}
	return out
}

func lessNil[T int64 | float64](a, b *T) bool {
	switch {
	case a == nil:
		return false
	case b == nil:
		return true
	}
	return *a < *b
}

// Group is a heading and its check-ins in your order.
type Group struct {
	Name  string `json:"name"`
	Items []Item `json:"items"`
}

// ByCategory is the check-ins under a heading per category ("Health" and "health " are one,
// shown as first written), A–Z, with Other last; groups in order (keys, see Key) come first,
// in that order.
func ByCategory(items []Item, order []string) []Group {
	var named []Group
	index := map[string]int{}
	var rest []Item
	for _, it := range items {
		if IsBlank(it.Category) {
			rest = append(rest, it)
			continue
		}
		k := Lower(Trim(it.Category))
		if i, ok := index[k]; ok {
			named[i].Items = append(named[i].Items, it)
			continue
		}
		index[k] = len(named)
		named = append(named, Group{Trim(it.Category), []Item{it}})
	}
	sort.SliceStable(named, func(i, j int) bool { return CompareFold(named[i].Name, named[j].Name) < 0 })
	all := named
	if len(rest) > 0 {
		all = append(all, Group{Other, rest})
	}
	if len(order) == 0 {
		return all
	}
	pos := map[string]int{}
	for i, k := range order {
		pos[k] = i // a key twice: its last place, as Kotlin's associate keeps
	}
	at := func(g Group) int {
		if p, ok := pos[Key(g.Name)]; ok {
			return p
		}
		return int(^uint(0) >> 1)
	}
	sort.SliceStable(all, func(i, j int) bool { return at(all[i]) < at(all[j]) })
	return all
}

// Key is how a group's place and folding are remembered: its name trimmed, in lower case.
func Key(category string) string { return Lower(Trim(category)) }

// MoveGroup is the group order (keys) after dragging the group at from to to in shown.
func MoveGroup(shown []string, from, to int) []string {
	keys := make([]string, len(shown))
	for i, s := range shown {
		keys[i] = Key(s)
	}
	if from < 0 || from >= len(keys) || to < 0 || to >= len(keys) {
		return keys
	}
	k := keys[from]
	keys = append(keys[:from], keys[from+1:]...)
	keys = append(keys[:to], append([]string{k}, keys[to:]...)...)
	return keys
}

// Categories is the categories in use, each once (as first written), A–Z.
func Categories(items []Item) []string {
	seen := map[string]bool{}
	var out []string
	for _, it := range items {
		c := Trim(it.Category)
		if c == "" || seen[Lower(c)] {
			continue
		}
		seen[Lower(c)] = true
		out = append(out, c)
	}
	sort.SliceStable(out, func(i, j int) bool { return CompareFold(out[i], out[j]) < 0 })
	return out
}

// ReorderWithin is the whole list's order (ids) after moving item from to to within group
// (ids in their current order); everything outside the group stays where it was.
func ReorderWithin(all, group []string, from, to int) []string {
	if from < 0 || from >= len(group) || to < 0 || to >= len(group) || from == to {
		return all
	}
	moved := append([]string{}, group...)
	k := moved[from]
	moved = append(moved[:from], moved[from+1:]...)
	moved = append(moved[:to], append([]string{k}, moved[to:]...)...)
	members := map[string]bool{}
	for _, g := range group {
		members[g] = true
	}
	out := make([]string, len(all))
	n := 0
	for i, id := range all {
		if members[id] {
			out[i] = moved[n]
			n++
		} else {
			out[i] = id
		}
	}
	return out
}

// AllFolded: every group in groups is folded.
func AllFolded(groups, folded []string) bool {
	f := map[string]bool{}
	for _, g := range folded {
		f[g] = true
	}
	for _, g := range groups {
		if !f[g] {
			return false
		}
	}
	return true
}

// Trim is s without the white space Kotlin's trim() takes off.
func Trim(s string) string { return strings.TrimFunc(s, links.IsKotlinSpace) }

// IsBlank: s is empty or only white space (Kotlin's isBlank).
func IsBlank(s string) bool { return Trim(s) == "" }

// CompareFold compares as Java's String.CASE_INSENSITIVE_ORDER: UTF-16 unit by unit, each in
// upper case then in lower case, then by length.
func CompareFold(a, b string) int {
	x, y := utf16.Encode([]rune(a)), utf16.Encode([]rune(b))
	for i := 0; i < len(x) && i < len(y); i++ {
		c1, c2 := rune(x[i]), rune(y[i])
		if c1 == c2 {
			continue
		}
		c1, c2 = upper(c1), upper(c2)
		if c1 == c2 {
			continue
		}
		c1, c2 = unit(unicode.ToLower(c1)), unit(unicode.ToLower(c2))
		if c1 != c2 {
			return int(c1) - int(c2)
		}
	}
	return len(x) - len(y)
}

// upper is Java's Character.toUpperCase(char): surrogate halves stay as they are.
func upper(c rune) rune {
	if utf16.IsSurrogate(c) {
		return c
	}
	return unit(unicode.ToUpper(c))
}

func unit(c rune) rune {
	if c > 0xFFFF {
		return c & 0xFFFF
	}
	return c
}

// Lower is Kotlin's lowercase() (Java's toLowerCase(Locale.ROOT)): simple lower case, with
// Java's two special cases: İ becomes "i̇", and Σ at the end of a word becomes ς.
func Lower(s string) string {
	r := []rune(s)
	var b strings.Builder
	for i, c := range r {
		switch {
		case c == 'İ':
			b.WriteString("i̇")
		case c == 'Σ' && finalSigma(r, i):
			b.WriteRune('ς')
		default:
			b.WriteRune(unicode.ToLower(c))
		}
	}
	return b.String()
}

// finalSigma: the Σ at i ends a word (a cased letter before it, none after), skipping marks.
func finalSigma(r []rune, i int) bool {
	before := false
	for j := i - 1; j >= 0; j-- {
		if ignorable(r[j]) {
			continue
		}
		before = cased(r[j])
		break
	}
	if !before {
		return false
	}
	for j := i + 1; j < len(r); j++ {
		if ignorable(r[j]) {
			continue
		}
		return !cased(r[j])
	}
	return true
}

func cased(c rune) bool { return unicode.IsUpper(c) || unicode.IsLower(c) || unicode.IsTitle(c) }

func ignorable(c rune) bool {
	return unicode.In(c, unicode.Mn, unicode.Me, unicode.Cf, unicode.Lm, unicode.Sk) || c == '\'' || c == '.' || c == ':' || c == '·' || c == '’'
}

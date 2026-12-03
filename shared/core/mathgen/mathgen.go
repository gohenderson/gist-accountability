// Package mathgen is the wake-up maths problems (android/core MathGen.kt). Answers are always
// positive whole numbers. Problems come from a seed through SplitMix64, written out here so
// every core makes the same problem from the same seed.
package mathgen

import "fmt"

// Rng is SplitMix64 (Steele, Lea and Flood, 2014), version 1 of Gist's generator.
type Rng struct{ state uint64 }

// New is a generator from seed (its 64 bits as they are).
func New(seed int64) *Rng { return &Rng{uint64(seed)} }

// Next is the next 64 bits.
func (r *Rng) Next() uint64 {
	r.state += 0x9E3779B97F4A7C15
	z := r.state
	z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9
	z = (z ^ (z >> 27)) * 0x94D049BB133111EB
	return z ^ (z >> 31)
}

// Between is a whole number from lo to hi, both included: lo plus the next 64 bits (unsigned)
// modulo the range's size.
func (r *Rng) Between(lo, hi int64) int64 {
	return lo + int64(r.Next()%uint64(hi-lo+1))
}

// Problem is a problem's text ("47 × 6 + 23") and answer.
type Problem struct {
	Text   string `json:"text"`
	Answer int64  `json:"answer"`
}

// Levels: 1 easy (47 + 38), 2 medium (47 × 6 + 23), 3 hard (47 × 38 + 512), 4 and above very
// hard (347 × 38 + 47 × 26).
const Levels = 4

// Make is a problem at level from seed. The numbers are drawn in the order they're written.
func Make(level int, seed int64) Problem {
	r := New(seed)
	switch level {
	case 1:
		a, b := r.Between(10, 99), r.Between(10, 99)
		return Problem{fmt.Sprintf("%d + %d", a, b), a + b}
	case 2:
		a, b, c := r.Between(10, 99), r.Between(3, 9), r.Between(10, 99)
		return Problem{fmt.Sprintf("%d × %d + %d", a, b, c), a*b + c}
	case 3:
		a, b, c := r.Between(11, 99), r.Between(11, 99), r.Between(100, 999)
		return Problem{fmt.Sprintf("%d × %d + %d", a, b, c), a*b + c}
	}
	a, b, c, d := r.Between(101, 999), r.Between(11, 99), r.Between(11, 99), r.Between(11, 99)
	return Problem{fmt.Sprintf("%d × %d + %d × %d", a, b, c, d), a*b + c*d}
}

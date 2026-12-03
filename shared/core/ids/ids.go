// Package ids is new ids for check-ins, steps, questions and the like.
package ids

import (
	"crypto/rand"
	"encoding/hex"
)

// New is a new id: 8 random lowercase hex digits.
func New() (string, error) {
	b := make([]byte, 4)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

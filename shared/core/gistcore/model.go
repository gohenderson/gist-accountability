package gistcore

import (
	"errors"

	"gist.dev/core/ids"
	"gist.dev/core/model"
)

// NormalizeCheckin reads a stored check-in (any form the apps have written) and gives it back
// in its canonical form, as JSON. Steps and questions saved without an id get new ones.
func NormalizeCheckin(checkin string) (canonical string, err error) {
	defer guard(&err)
	newID := func() string {
		id, err := ids.New()
		if err != nil {
			panic(err)
		}
		return id
	}
	b, err := model.Normalize([]byte(checkin), newID)
	if err != nil {
		return "", errors.New("invalid: " + err.Error())
	}
	return string(b), nil
}

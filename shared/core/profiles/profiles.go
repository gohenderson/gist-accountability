// Package profiles is the profiles on one phone (table profile) and the device-wide values
// (table app_state, such as which profile you're on): the Go twin of the Kotlin core's
// ProfileList and GistDb's state. Everything a profile keeps carries its id; the first
// profile's id is "".
package profiles

import (
	"strings"

	"gist.dev/core/dbx"
	"gist.dev/core/links"
)

const (
	Default     = ""
	DefaultName = "Personal"
	KeyCurrent  = "currentProfile"
)

// Profile is one profile.
type Profile struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// Tables a profile keeps rows in, children first (they'd go with their parents by foreign key
// too).
var Tables = []string{"answer", "question", "step", "checkin_trigger", "checkin_share",
	"checkin", "slot_result", "pending", "deleted_item", "setting", "comment", "pending_effect"}

func str(r dbx.Row, k string) string { v, _ := r[k].(string); return v }

// All is every profile in order, the first one first (it's there even before it has a row).
func All(db dbx.DB) ([]Profile, error) {
	rows, err := db.Query("SELECT id, name FROM profile ORDER BY position, rowid")
	if err != nil {
		return nil, err
	}
	out := []Profile{}
	hasDefault := false
	for _, r := range rows {
		p := Profile{str(r, "id"), str(r, "name")}
		hasDefault = hasDefault || p.ID == Default
		out = append(out, p)
	}
	if !hasDefault {
		out = append([]Profile{{Default, DefaultName}}, out...)
	}
	return out, nil
}

func trim(s string) string { return strings.TrimFunc(s, links.IsKotlinSpace) }

// Add adds an empty profile id called name ("Profile" if blank), last.
func Add(db dbx.DB, id, name string) (Profile, error) {
	p := Profile{id, trim(name)}
	if p.Name == "" {
		p.Name = "Profile"
	}
	rows, err := db.Query("SELECT position FROM profile")
	if err != nil {
		return p, err
	}
	var max int64
	for _, r := range rows {
		if n, ok := r["position"].(int64); ok && n > max {
			max = n
		}
	}
	_, err = db.Exec("INSERT INTO profile (id, name, position) VALUES (?, ?, ?)", p.ID, p.Name, max+1)
	return p, err
}

// Rename calls profile id name (blank: unchanged). The first profile gets its row if it has none.
func Rename(db dbx.DB, id, name string) error {
	n := trim(name)
	if n == "" {
		return nil
	}
	rows, err := db.Query("SELECT id FROM profile WHERE id = ?", id)
	if err != nil {
		return err
	}
	switch {
	case len(rows) > 0:
		_, err = db.Exec("UPDATE profile SET name = ? WHERE id = ?", n, id)
	case id == Default:
		_, err = db.Exec("INSERT INTO profile (id, name, position) VALUES (?, ?, ?)", Default, n, int64(0))
	}
	return err
}

// Delete deletes profile id and everything it keeps.
func Delete(db dbx.DB, id string) error {
	var s []dbx.Stmt
	for _, t := range Tables {
		s = append(s, dbx.Stmt{SQL: "DELETE FROM " + t + " WHERE profile_id = ?", Args: []dbx.Value{id}})
	}
	s = append(s, dbx.Stmt{SQL: "DELETE FROM profile WHERE id = ?", Args: []dbx.Value{id}})
	_, err := db.Batch(s)
	return err
}

// State is a device-wide value, or "" and false.
func State(db dbx.DB, key string) (string, bool, error) {
	rows, err := db.Query("SELECT value FROM app_state WHERE key = ?", key)
	if err != nil || len(rows) == 0 {
		return "", false, err
	}
	v, ok := rows[0]["value"].(string)
	return v, ok, nil
}

// SetState sets a device-wide value (nil removes it).
func SetState(db dbx.DB, key string, value *string) error {
	var err error
	if value == nil {
		_, err = db.Exec("DELETE FROM app_state WHERE key = ?", key)
	} else {
		_, err = db.Exec("INSERT OR REPLACE INTO app_state (key, value) VALUES (?, ?)", key, *value)
	}
	return err
}

// Current is the profile you're on (the first if the one saved is gone).
func Current(db dbx.DB) (string, error) {
	id, ok, err := State(db, KeyCurrent)
	if err != nil || !ok {
		return Default, err
	}
	all, err := All(db)
	for _, p := range all {
		if p.ID == id {
			return id, err
		}
	}
	return Default, err
}

// SetCurrent makes id the profile you're on, if it's there.
func SetCurrent(db dbx.DB, id string) error {
	all, err := All(db)
	if err != nil {
		return err
	}
	for _, p := range all {
		if p.ID == id {
			return SetState(db, KeyCurrent, &id)
		}
	}
	return nil
}

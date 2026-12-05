// Package settings is a profile's settings and sync bookkeeping (table setting): typed values
// by namespace and key. Types: i (int), l (long), b (boolean), f (float), s (text) and set (a
// set of texts, kept as a sorted JSON list). It is the Go twin of the Kotlin core's DbPrefs.
package settings

import (
	"encoding/json"
	"sort"
	"strconv"

	"gist.dev/core/dbx"
)

// Types.
const (
	Int    = "i"
	Long   = "l"
	Bool   = "b"
	Float  = "f"
	String = "s"
	Set    = "set"
)

// Value is one setting: its type and value (int64, bool, string, a float's text, []string).
type Value struct {
	Type  string
	Value any
}

func decode(typ, text string) (any, bool) {
	switch typ {
	case Int:
		n, err := strconv.ParseInt(text, 10, 32)
		return n, err == nil
	case Long:
		n, err := strconv.ParseInt(text, 10, 64)
		return n, err == nil
	case Bool:
		return text == "1", true
	case Float:
		if _, err := strconv.ParseFloat(text, 32); err != nil {
			return nil, false
		}
		return text, true
	case String:
		return text, true
	case Set:
		var raw []json.RawMessage
		if json.Unmarshal([]byte(text), &raw) != nil {
			return nil, false
		}
		out := make([]string, 0, len(raw))
		for _, r := range raw {
			var s string
			if json.Unmarshal(r, &s) != nil {
				out = append(out, string(r)) // a number or such: as its text
				continue
			}
			out = append(out, s)
		}
		return out, true
	}
	return nil, false
}

// Load is namespace ns's settings: key → value. Values that can't be read are left out.
func Load(db dbx.DB, profile, ns string) (map[string]Value, error) {
	rows, err := db.Query("SELECT key, type, value FROM setting WHERE profile_id = ? AND ns = ?", profile, ns)
	if err != nil {
		return nil, err
	}
	out := map[string]Value{}
	for _, r := range rows {
		k, _ := r["key"].(string)
		t, _ := r["type"].(string)
		text, ok := r["value"].(string)
		if !ok {
			continue
		}
		if v, ok := decode(t, text); ok {
			out[k] = Value{t, v}
		}
	}
	return out, nil
}

// Put is one change: a value, or nil to remove the key.
type Put struct {
	Key   string
	Value *Value
}

// text is v as the table keeps it; false if v isn't its type's kind of value.
func text(v Value) (string, bool) {
	switch v.Type {
	case Int, Long:
		n, ok := v.Value.(int64)
		if v.Type == Int && (n < -1<<31 || n > 1<<31-1) {
			return "", false
		}
		return strconv.FormatInt(n, 10), ok
	case Bool:
		b, ok := v.Value.(bool)
		if b {
			return "1", ok
		}
		return "0", ok
	case Float, String:
		s, ok := v.Value.(string)
		if v.Type == Float {
			if _, err := strconv.ParseFloat(s, 32); err != nil {
				return "", false
			}
		}
		return s, ok
	case Set:
		l, ok := v.Value.([]string)
		if !ok {
			return "", false
		}
		seen := map[string]bool{}
		out := []string{}
		for _, s := range l {
			if !seen[s] {
				seen[s] = true
				out = append(out, s)
			}
		}
		sort.Strings(out)
		b, _ := json.Marshal(out)
		return string(b), true
	}
	return "", false
}

// Invalid: a put that isn't its type's kind of value.
type Invalid string

func (e Invalid) Error() string { return "setting " + string(e) + ": not its type's value" }

// Commit applies puts to namespace ns in order (after clearing it, with clear).
func Commit(db dbx.DB, profile, ns string, clear bool, puts []Put) error {
	var s []dbx.Stmt
	if clear {
		s = append(s, dbx.Stmt{SQL: "DELETE FROM setting WHERE profile_id = ? AND ns = ?", Args: []dbx.Value{profile, ns}})
	}
	for _, p := range puts {
		if p.Value == nil {
			s = append(s, dbx.Stmt{SQL: "DELETE FROM setting WHERE profile_id = ? AND ns = ? AND key = ?", Args: []dbx.Value{profile, ns, p.Key}})
			continue
		}
		t, ok := text(*p.Value)
		if !ok {
			return Invalid(p.Key)
		}
		s = append(s, dbx.Stmt{SQL: "INSERT OR REPLACE INTO setting (profile_id, ns, key, type, value) VALUES (?, ?, ?, ?, ?)",
			Args: []dbx.Value{profile, ns, p.Key, p.Value.Type, t}})
	}
	if len(s) == 0 {
		return nil
	}
	_, err := db.Batch(s)
	return err
}

// GetBool is a boolean setting, or def.
func GetBool(db dbx.DB, profile, ns, key string, def bool) (bool, error) {
	m, err := Load(db, profile, ns)
	if v, ok := m[key]; ok && v.Type == Bool {
		return v.Value.(bool), err
	}
	return def, err
}

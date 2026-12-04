// Package dbx is the database as the core sees it until G5: gist.db through the app's own
// connection (CONTRACT.md, "The database adapter"). The app opens the transaction and runs a
// command inside it; the core reads and writes through DB on the same thread, in a few coarse
// calls, and returns an error to roll everything back.
package dbx

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
)

// Value is a SQLite value: nil, int64, float64, string or []byte.
type Value any

// Row is a row: column → value.
type Row map[string]Value

// Stmt is a statement and its arguments, for Batch.
type Stmt struct {
	SQL  string
	Args []Value
}

// DB is the app's connection, inside the transaction the app opened.
type DB interface {
	Query(sql string, args ...Value) ([]Row, error)
	// Exec runs a statement that returns no rows; how many rows it changed.
	Exec(sql string, args ...Value) (int64, error)
	// Batch runs statements in order, stopping at the first error; how many rows they changed.
	Batch(stmts []Stmt) (int64, error)
}

// Savepoint runs fn inside a savepoint: undone (only fn's writes) when it returns an error.
func Savepoint(db DB, name string, fn func() error) error {
	if _, err := db.Exec("SAVEPOINT " + name); err != nil {
		return err
	}
	if err := fn(); err != nil {
		if _, e := db.Exec("ROLLBACK TO " + name); e != nil {
			return errors.Join(err, e)
		}
		if _, e := db.Exec("RELEASE " + name); e != nil {
			return errors.Join(err, e)
		}
		return err
	}
	_, err := db.Exec("RELEASE " + name)
	return err
}

// --- crossing as JSON ----------------------------------------------------------------------
//
// A value crosses as: null; a whole number (64 bits, exact); {"real": x}; text; {"blob":
// base64}. Reals are marked so 2.0 stays a real and 2 an integer.

type real struct {
	Real float64 `json:"real"`
}

type blob struct {
	Blob []byte `json:"blob"`
}

func encodeValue(v Value) (any, error) {
	switch x := v.(type) {
	case nil:
		return nil, nil
	case int64:
		return x, nil
	case int:
		return int64(x), nil
	case float64:
		return real{x}, nil
	case string:
		return x, nil
	case []byte:
		return blob{x}, nil
	case bool:
		if x {
			return int64(1), nil
		}
		return int64(0), nil
	}
	return nil, fmt.Errorf("not a SQLite value: %T", v)
}

// EncodeValues is values as JSON.
func EncodeValues(vs []Value) ([]byte, error) {
	out := make([]any, len(vs))
	for i, v := range vs {
		e, err := encodeValue(v)
		if err != nil {
			return nil, err
		}
		out[i] = e
	}
	return json.Marshal(out)
}

func decodeValue(m json.RawMessage) (Value, error) {
	t := bytes.TrimSpace(m)
	switch {
	case len(t) == 0 || string(t) == "null":
		return nil, nil
	case t[0] == '"':
		var s string
		err := json.Unmarshal(t, &s)
		return s, err
	case t[0] == '{':
		var o map[string]json.RawMessage
		if err := json.Unmarshal(t, &o); err != nil {
			return nil, err
		}
		if r, ok := o["real"]; ok {
			var f float64
			err := json.Unmarshal(r, &f)
			return f, err
		}
		if b, ok := o["blob"]; ok {
			var s string
			if err := json.Unmarshal(b, &s); err != nil {
				return nil, err
			}
			return base64.StdEncoding.DecodeString(s)
		}
		return nil, errors.New("not a SQLite value: " + string(t))
	}
	d := json.NewDecoder(bytes.NewReader(t))
	d.UseNumber()
	var n json.Number
	if err := d.Decode(&n); err != nil {
		return nil, err
	}
	if i, err := n.Int64(); err == nil {
		return i, nil
	}
	return n.Float64() // a plain number with a point: a real
}

// DecodeValues reads EncodeValues' JSON.
func DecodeValues(b []byte) ([]Value, error) {
	var raw []json.RawMessage
	if len(bytes.TrimSpace(b)) == 0 {
		return nil, nil
	}
	if err := json.Unmarshal(b, &raw); err != nil {
		return nil, err
	}
	out := make([]Value, len(raw))
	for i, r := range raw {
		v, err := decodeValue(r)
		if err != nil {
			return nil, err
		}
		out[i] = v
	}
	return out, nil
}

// EncodeRows is rows as JSON: [{column: value}].
func EncodeRows(rows []Row) ([]byte, error) {
	out := make([]map[string]any, len(rows))
	for i, r := range rows {
		m := map[string]any{}
		for k, v := range r {
			e, err := encodeValue(v)
			if err != nil {
				return nil, err
			}
			m[k] = e
		}
		out[i] = m
	}
	return json.Marshal(out)
}

// DecodeRows reads EncodeRows' JSON.
func DecodeRows(b []byte) ([]Row, error) {
	var raw []map[string]json.RawMessage
	if err := json.Unmarshal(b, &raw); err != nil {
		return nil, err
	}
	out := make([]Row, len(raw))
	for i, r := range raw {
		row := Row{}
		for k, m := range r {
			v, err := decodeValue(m)
			if err != nil {
				return nil, err
			}
			row[k] = v
		}
		out[i] = row
	}
	return out, nil
}

// EncodeStmts is statements as JSON: [{"sql", "args"}].
func EncodeStmts(stmts []Stmt) ([]byte, error) {
	type s struct {
		SQL  string          `json:"sql"`
		Args json.RawMessage `json:"args"`
	}
	out := make([]s, len(stmts))
	for i, st := range stmts {
		a, err := EncodeValues(st.Args)
		if err != nil {
			return nil, err
		}
		out[i] = s{st.SQL, a}
	}
	return json.Marshal(out)
}

// Category is an error's category for the facade: "conflict" for a constraint, else "internal".
func Category(err error) string {
	if strings.Contains(strings.ToLower(err.Error()), "constraint") {
		return "conflict"
	}
	return "internal"
}

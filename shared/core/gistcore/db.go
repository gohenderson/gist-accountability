package gistcore

import (
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"gist.dev/core/commands"
	"gist.dev/core/dbx"
)

// Sql is the app's database connection, inside a transaction the app opened (CONTRACT.md, "The
// database adapter"). Values cross as JSON (see package dbx): args is a list, a query's rows are
// [{column: value}], a batch is [{"sql", "args"}]. The app answers on the thread that called
// into the core.
type Sql interface {
	Query(sql, args string) (string, error)
	// Exec runs a statement that returns no rows; how many rows it changed.
	Exec(sql, args string) (int64, error)
	// Batch runs statements in order, stopping at the first error; how many rows they changed.
	Batch(stmts string) (int64, error)
	// ThreadID is the app's current thread (for the trial's checks).
	ThreadID() int64
}

// bridge is the app's Sql as a dbx.DB.
type bridge struct{ s Sql }

func (b bridge) Query(sql string, args ...dbx.Value) ([]dbx.Row, error) {
	a, err := dbx.EncodeValues(args)
	if err != nil {
		return nil, err
	}
	rows, err := b.s.Query(sql, string(a))
	if err != nil {
		return nil, err
	}
	return dbx.DecodeRows([]byte(rows))
}

func (b bridge) Exec(sql string, args ...dbx.Value) (int64, error) {
	a, err := dbx.EncodeValues(args)
	if err != nil {
		return 0, err
	}
	return b.s.Exec(sql, string(a))
}

func (b bridge) Batch(stmts []dbx.Stmt) (int64, error) {
	s, err := dbx.EncodeStmts(stmts)
	if err != nil {
		return 0, err
	}
	return b.s.Batch(string(s))
}

// DatabaseTrial runs the proof of concept before G2 on a database the app made with
// TrialSchema, inside a transaction the app opened, and reports what it found as JSON
// {"problems": [...], "threads": [...], "calls": n}.
func DatabaseTrial(s Sql) (report string, err error) {
	defer guard(&err)
	return toJSON(dbx.Trial(bridge{s}, s.ThreadID))
}

// TrialSchema is the trial's tables (statements separated by ";\n").
func TrialSchema() string { return dbx.TrialSchema }

// DatabaseTrialFail writes a row and then fails, so the app's transaction must roll it back.
func DatabaseTrialFail(s Sql) (err error) {
	defer guard(&err)
	if err := dbx.TrialWritesThenFails(bridge{s}); err != nil {
		return errors.New(dbx.Category(err) + ": " + err.Error())
	}
	return nil
}

// BenchEcho reads a JSON payload and writes it back, as a command's arguments and answer would
// cross: JSON {"goNs" (the core's own time), "data"}.
func BenchEcho(payload string) (out string, err error) {
	defer guard(&err)
	t := time.Now()
	var v any
	if err := json.Unmarshal([]byte(payload), &v); err != nil {
		return "", errors.New("invalid: not JSON")
	}
	data, err := json.Marshal(v)
	if err != nil {
		return "", err
	}
	return toJSON(map[string]any{"goNs": time.Since(t).Nanoseconds(), "data": json.RawMessage(data)})
}

// BenchEchoNanos is BenchEcho's own time (nanoseconds), without sending the data back: the
// core's share of a call, measured without reading its answer.
func BenchEchoNanos(payload string) (ns int64, err error) {
	defer guard(&err)
	t := time.Now()
	var v any
	if err := json.Unmarshal([]byte(payload), &v); err != nil {
		return 0, errors.New("invalid: not JSON")
	}
	if _, err := json.Marshal(v); err != nil {
		return 0, err
	}
	return time.Since(t).Nanoseconds(), nil
}

// BenchQuery reads every row of table through the app's connection, as a command's reads
// would; how many rows.
func BenchQuery(s Sql, table string) (rows int, err error) {
	defer guard(&err)
	r, err := bridge{s}.Query("SELECT * FROM " + table)
	return len(r), err
}

// Run runs one call on the database (package commands: {"call", "args"} → its answer, JSON),
// through the app's connection inside the transaction the app opened. The app rolls the
// transaction back when it returns an error.
func Run(s Sql, request string) (answer string, err error) {
	defer guard(&err)
	out, err := commands.Run(bridge{s}, []byte(request))
	if err != nil {
		if errors.Is(err, commands.ErrInvalid) {
			return "", err // "invalid: …"
		}
		return "", fmt.Errorf("%s: %v", dbx.Category(err), err)
	}
	return string(out), nil
}

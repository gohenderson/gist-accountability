package dbx

import (
	"bytes"
	"fmt"
	"math"
)

// The proof of concept before G2 (CONTRACT.md): a command that does what G2's commands will,
// through the app's connection, and checks it worked. Run in a transaction the app opened, on a
// database made for it (never gist.db).

// Report is what the trial found.
type Report struct {
	Problems []string `json:"problems"`
	Threads  []int64  `json:"threads"` // the thread of every call into the app (all one)
	Calls    int      `json:"calls"`   // calls into the app
}

// TrialSchema is the trial's tables, created by the app before the trial: two of its own and
// G2's pending_effect.
const TrialSchema = `CREATE TABLE trial_a (id INTEGER PRIMARY KEY, v);
CREATE TABLE trial_b (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE);
CREATE TABLE pending_effect (kind TEXT NOT NULL, key TEXT NOT NULL, seq INTEGER NOT NULL, payload TEXT NOT NULL,
  created_at INTEGER NOT NULL, PRIMARY KEY (kind, key))`

// MaxSafe is 2^53 + 1: the first whole number a 64-bit float can't hold.
const MaxSafe = int64(1)<<53 + 1

// Values is what the trial writes and reads back: null, empty text, a blob, a large whole
// number, a negative real, a real that's whole, and text outside Latin-1.
var Values = []Value{nil, "", []byte{0, 1, 255}, MaxSafe, -0.5, 2.0, "é😀", math.MaxInt64}

type counting struct {
	DB
	calls  int
	thread func() int64
	seen   []int64
}

func (c *counting) note() {
	c.calls++
	t := c.thread()
	for _, s := range c.seen {
		if s == t {
			return
		}
	}
	c.seen = append(c.seen, t)
}

func (c *counting) Query(sql string, args ...Value) ([]Row, error) {
	c.note()
	return c.DB.Query(sql, args...)
}

func (c *counting) Exec(sql string, args ...Value) (int64, error) {
	c.note()
	return c.DB.Exec(sql, args...)
}

func (c *counting) Batch(stmts []Stmt) (int64, error) {
	c.note()
	return c.DB.Batch(stmts)
}

// Trial runs the trial; thread is the app's current thread id, asked on every call.
func Trial(db DB, thread func() int64) Report {
	c := &counting{DB: db, thread: thread}
	var problems []string
	fail := func(f string, a ...any) { problems = append(problems, fmt.Sprintf(f, a...)) }

	// 1. One batch: rows in two tables and an effect written twice (it coalesces, seq rises).
	// Android 10's SQLite (3.22) has no upsert (ON CONFLICT … DO UPDATE, 3.24), so an effect is
	// coalesced as an update, then an insert that only lands when there was nothing to update.
	effect := func(payload string, at int64) []Stmt {
		return []Stmt{
			{"UPDATE pending_effect SET seq = seq + 1, payload = ? WHERE kind = ? AND key = ?", []Value{payload, "alarm", "c1"}},
			{"INSERT OR IGNORE INTO pending_effect (kind, key, seq, payload, created_at) VALUES (?, ?, 1, ?, ?)", []Value{"alarm", "c1", payload, at}},
		}
	}
	var stmts []Stmt
	for i, v := range Values {
		stmts = append(stmts, Stmt{"INSERT INTO trial_a (id, v) VALUES (?, ?)", []Value{int64(i + 1), v}})
	}
	stmts = append(stmts, Stmt{"INSERT INTO trial_b (name) VALUES (?)", []Value{"one"}})
	stmts = append(stmts, effect(`{"v":1}`, 1)...)              // inserts
	stmts = append(stmts, effect(`{"v":1,"again":true}`, 2)...) // updates
	if n, err := c.Batch(stmts); err != nil {
		fail("batch: %v", err)
	} else if want := int64(len(Values) + 3); n != want {
		fail("batch changed %d rows, want %d", n, want)
	}

	// 2. Values come back as they went in.
	rows, err := c.Query("SELECT id, v, typeof(v) AS t FROM trial_a ORDER BY id")
	if err != nil || len(rows) != len(Values) {
		fail("read values: %v (%d rows)", err, len(rows))
	} else {
		for i, r := range rows {
			if !same(r["v"], Values[i]) {
				fail("value %d came back as %#v (%v), want %#v", i, r["v"], r["t"], Values[i])
			}
		}
	}
	// Arguments to a query keep their types too: a blob and a large number find their rows.
	for _, v := range []Value{[]byte{0, 1, 255}, MaxSafe, -0.5} {
		r, err := c.Query("SELECT count(*) AS n FROM trial_a WHERE v = ?", v)
		if err != nil || len(r) != 1 || !same(r[0]["n"], int64(1)) {
			fail("query argument %#v: %v %v", v, r, err)
		}
	}
	if r, err := c.Query("SELECT seq, payload FROM pending_effect WHERE kind = ? AND key = ?", "alarm", "c1"); err != nil || len(r) != 1 ||
		!same(r[0]["seq"], int64(2)) || !same(r[0]["payload"], `{"v":1,"again":true}`) {
		fail("pending effect: %v %v", r, err)
	}

	// 3. A savepoint undoes only its own writes.
	err = Savepoint(c, "trial", func() error {
		if _, err := c.Exec("INSERT INTO trial_b (name) VALUES (?)", "two"); err != nil {
			return err
		}
		_, err := c.Exec("INSERT INTO trial_b (name) VALUES (?)", "one") // a constraint error
		return err
	})
	if err == nil || Category(err) != "conflict" {
		fail("savepoint: the duplicate wasn't refused as a conflict: %v", err)
	}
	if r, err := c.Query("SELECT name FROM trial_b ORDER BY name"); err != nil || len(r) != 1 || !same(r[0]["name"], "one") {
		fail("after the savepoint rolled back: %v %v", r, err)
	}
	// ...and keeps them when it succeeds.
	if err := Savepoint(c, "trial2", func() error {
		_, err := c.Exec("INSERT INTO trial_b (name) VALUES (?)", "three")
		return err
	}); err != nil {
		fail("savepoint that succeeds: %v", err)
	}
	if n, err := c.Exec("UPDATE trial_a SET v = v WHERE id <= ?", int64(3)); err != nil || n != 3 {
		fail("exec's count of changed rows: %d %v", n, err)
	}

	if len(c.seen) != 1 {
		fail("calls came on %d threads", len(c.seen))
	}
	if problems == nil {
		problems = []string{}
	}
	return Report{Problems: problems, Threads: c.seen, Calls: c.calls}
}

// TrialWritesThenFails writes a row, then fails: the app's transaction must leave nothing.
func TrialWritesThenFails(db DB) error {
	if _, err := db.Exec("INSERT INTO trial_b (name) VALUES (?)", "should not stay"); err != nil {
		return err
	}
	return fmt.Errorf("the trial fails on purpose")
}

func same(a, b Value) bool {
	switch x := a.(type) {
	case []byte:
		y, ok := b.([]byte)
		return ok && bytes.Equal(x, y)
	case int:
		return same(int64(x), b)
	}
	if y, ok := b.(int); ok {
		return same(a, int64(y))
	}
	return a == b
}

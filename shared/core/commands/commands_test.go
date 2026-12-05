package commands

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"reflect"
	"regexp"
	"sort"
	"strings"
	"testing"

	"gist.dev/core/dbx"
)

var update = flag.Bool("update", false, "write the answers and rows after in vectors/comments.json")

// memDB is gist.db's comment and pending_effect tables in memory, for the statements the core
// writes (anything else fails the test, so new SQL gets added here). The real SQL runs on
// SQLite in the Kotlin core's test of the same vectors and on the emulator.
type memDB struct {
	t        *testing.T
	comments map[[2]string]dbx.Row // (profile, id)
	effects  map[[3]string]dbx.Row // (profile, kind, key)
	tables   map[string][]dbx.Row  // slot_result, answer: rows, with simple SQL
	plain    bool                  // every table as plain rows (the profiles cases)
}

func newMemDB(t *testing.T) *memDB {
	return &memDB{t: t, comments: map[[2]string]dbx.Row{}, effects: map[[3]string]dbx.Row{}, tables: map[string][]dbx.Row{}}
}

var (
	selectRE = regexp.MustCompile(`^SELECT (\*|[a-z_, ]+) FROM ([a-z_]+)(?: WHERE (.+?))?(?: ORDER BY ([a-z_, ]+))?$`)
	updateRE = regexp.MustCompile(`^UPDATE ([a-z_]+) SET ([a-z_]+) = \? WHERE (.+)$`)
	deleteRE = regexp.MustCompile(`^DELETE FROM ([a-z_]+) WHERE (.+)$`)
	insertRE = regexp.MustCompile(`^INSERT (?:OR REPLACE )?INTO ([a-z_]+) \(([a-z_, ]+)\) VALUES \([?, ]+\)$`)
)

// primaryKeys: the tables INSERT OR REPLACE is used on, and their keys.
var primaryKeys = map[string][]string{"deleted_item": {"profile_id", "item_id"}, "setting": {"profile_id", "ns", "key"}, "app_state": {"key"}}

// generic: tables memDB keeps as plain rows (the comment and pending_effect statements have their own cases).
func (m *memDB) generic(table string) bool {
	return m.plain || table != "comment" && table != "pending_effect"
}

// matches is "col = ? AND col = ?" on a row.
func matches(r dbx.Row, where string, args []dbx.Value) bool {
	if where == "" {
		return true
	}
	for i, cond := range strings.Split(where, " AND ") {
		col := strings.TrimSuffix(cond, " = ?")
		if r[col] != args[i] {
			return false
		}
	}
	return true
}

const commentCols = "id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at"

func less(a, b dbx.Value) bool {
	switch x := a.(type) {
	case int64:
		y, _ := b.(int64)
		return x < y
	case string:
		y, _ := b.(string)
		return x < y
	}
	return false
}

func (m *memDB) Query(sql string, args ...dbx.Value) ([]dbx.Row, error) {
	s := func(i int) string { return args[i].(string) }
	var rows []dbx.Row
	switch {
	case strings.HasPrefix(sql, "SELECT "+commentCols+" FROM comment WHERE "):
		where := strings.TrimSuffix(strings.TrimPrefix(sql, "SELECT "+commentCols+" FROM comment WHERE "), " ORDER BY created_at, id")
		for k, r := range m.comments {
			if k[0] != s(0) {
				continue
			}
			switch where {
			case "profile_id = ?":
			case "profile_id = ? AND thread = ? AND deleted = 0":
				if r["thread"] != s(1) || r["deleted"] != int64(0) {
					continue
				}
			case "profile_id = ? AND id = ?":
				if k[1] != s(1) {
					continue
				}
			default:
				m.t.Fatalf("memDB: no query %q", sql)
			}
			rows = append(rows, r)
		}
		sort.Slice(rows, func(i, j int) bool {
			a, b := rows[i], rows[j]
			if a["created_at"] != b["created_at"] {
				return a["created_at"].(int64) < b["created_at"].(int64)
			}
			return a["id"].(string) < b["id"].(string)
		})
	case selectRE.MatchString(sql) && m.generic(selectRE.FindStringSubmatch(sql)[2]):
		g := selectRE.FindStringSubmatch(sql)
		for _, r := range m.tables[g[2]] {
			if !matches(r, g[3], args) {
				continue
			}
			if g[1] == "*" {
				rows = append(rows, r)
			} else {
				x := dbx.Row{}
				for _, c := range strings.Split(g[1], ", ") {
					x[c] = r[c]
				}
				rows = append(rows, x)
			}
		}
		if g[4] != "" {
			cols := strings.Split(g[4], ", ")
			sort.SliceStable(rows, func(i, j int) bool {
				for _, c := range cols {
					if rows[i][c] != rows[j][c] {
						return less(rows[i][c], rows[j][c])
					}
				}
				return false
			})
		}
	case sql == "SELECT payload FROM pending_effect WHERE profile_id = ? AND kind = ? AND key = ?":
		if r, ok := m.effects[[3]string{s(0), s(1), s(2)}]; ok {
			rows = append(rows, dbx.Row{"payload": r["payload"]})
		}
	default:
		m.t.Fatalf("memDB: no query %q", sql)
	}
	return rows, nil
}

func (m *memDB) Exec(sql string, args ...dbx.Value) (int64, error) {
	switch {
	case updateRE.MatchString(sql):
		g := updateRE.FindStringSubmatch(sql)
		n := int64(0)
		for _, r := range m.tables[g[1]] {
			if matches(r, g[3], args[1:]) {
				r[g[2]] = args[0]
				n++
			}
		}
		return n, nil
	case sql == "DELETE FROM comment WHERE profile_id = ? AND thread = ?" && !m.plain:
		n := int64(0)
		for k, r := range m.comments {
			if k[0] == args[0] && r["thread"] == args[1] {
				delete(m.comments, k)
				n++
			}
		}
		return n, nil
	case deleteRE.MatchString(sql) && m.generic(deleteRE.FindStringSubmatch(sql)[1]):
		g := deleteRE.FindStringSubmatch(sql)
		var kept []dbx.Row
		n := int64(0)
		for _, r := range m.tables[g[1]] {
			if matches(r, g[2], args) {
				n++
			} else {
				kept = append(kept, r)
			}
		}
		m.tables[g[1]] = kept
		return n, nil
	case insertRE.MatchString(sql) && m.generic(insertRE.FindStringSubmatch(sql)[1]):
		g := insertRE.FindStringSubmatch(sql)
		r := dbx.Row{}
		for i, c := range strings.Split(g[2], ", ") {
			r[c] = args[i]
		}
		if key, ok := primaryKeys[g[1]]; ok && strings.HasPrefix(sql, "INSERT OR REPLACE") {
			var kept []dbx.Row
			for _, x := range m.tables[g[1]] {
				same := true
				for _, k := range key {
					same = same && x[k] == r[k]
				}
				if !same {
					kept = append(kept, x)
				}
			}
			m.tables[g[1]] = kept
		}
		m.tables[g[1]] = append(m.tables[g[1]], r)
		return 1, nil
	case sql == "INSERT OR REPLACE INTO comment (profile_id, "+commentCols+") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)":
		r := dbx.Row{}
		for i, c := range strings.Split(commentCols, ", ") {
			r[c] = args[i+1]
		}
		m.comments[[2]string{args[0].(string), args[1].(string)}] = r
		return 1, nil
	case sql == "UPDATE pending_effect SET seq = seq + 1, payload = ? WHERE profile_id = ? AND kind = ? AND key = ?":
		k := [3]string{args[1].(string), args[2].(string), args[3].(string)}
		if r, ok := m.effects[k]; ok {
			r["seq"] = r["seq"].(int64) + 1
			r["payload"] = args[0]
			return 1, nil
		}
		return 0, nil
	case sql == "INSERT OR IGNORE INTO pending_effect (profile_id, kind, key, seq, payload, created_at) VALUES (?, ?, ?, 1, ?, ?)":
		k := [3]string{args[0].(string), args[1].(string), args[2].(string)}
		if _, ok := m.effects[k]; ok {
			return 0, nil
		}
		m.effects[k] = dbx.Row{"seq": int64(1), "payload": args[3], "created_at": args[4], "failures": int64(0)}
		return 1, nil
	}
	m.t.Fatalf("memDB: no statement %q", sql)
	return 0, nil
}

func (m *memDB) Batch(stmts []dbx.Stmt) (int64, error) {
	var n int64
	for _, s := range stmts {
		c, err := m.Exec(s.SQL, s.Args...)
		if err != nil {
			return n, err
		}
		n += c
	}
	return n, nil
}

type commentRow struct {
	Profile   string `json:"profile"`
	ID        string `json:"id"`
	Thread    string `json:"thread"`
	Text      string `json:"text"`
	Name      string `json:"name"`
	Mine      bool   `json:"mine"`
	Via       string `json:"via"`
	At        int64  `json:"at"`
	UpdatedAt int64  `json:"updatedAt"`
	Deleted   bool   `json:"deleted"`
	GotAt     int64  `json:"gotAt"`
}

type effectRow struct {
	Profile   string `json:"profile"`
	Kind      string `json:"kind"`
	Key       string `json:"key"`
	Seq       int64  `json:"seq"`
	Payload   string `json:"payload"`
	CreatedAt int64  `json:"createdAt"`
	Failures  int64  `json:"failures"`
}

type vcase struct {
	About         string          `json:"about"`
	Comments      []commentRow    `json:"comments"`
	Effects       []effectRow     `json:"effects"`
	Request       json.RawMessage `json:"request"`
	Answer        json.RawMessage `json:"answer,omitempty"`
	Error         string          `json:"error,omitempty"`
	CommentsAfter []commentRow    `json:"commentsAfter"`
	EffectsAfter  []effectRow     `json:"effectsAfter"`
}

type vfile struct {
	About string  `json:"about"`
	Cases []vcase `json:"cases"`
}

func b2i(b bool) int64 {
	if b {
		return 1
	}
	return 0
}

func (m *memDB) load(c vcase) {
	for _, r := range c.Comments {
		m.comments[[2]string{r.Profile, r.ID}] = dbx.Row{"id": r.ID, "thread": r.Thread, "text": r.Text, "author_name": r.Name,
			"mine": b2i(r.Mine), "via": r.Via, "created_at": r.At, "updated_at": r.UpdatedAt, "deleted": b2i(r.Deleted), "got_at": r.GotAt}
	}
	for _, e := range c.Effects {
		m.effects[[3]string{e.Profile, e.Kind, e.Key}] = dbx.Row{"seq": e.Seq, "payload": e.Payload, "created_at": e.CreatedAt, "failures": e.Failures}
	}
}

// rows: the tables after, in a fixed order (profile, then id / kind and key).
func (m *memDB) rows() ([]commentRow, []effectRow) {
	cs := []commentRow{}
	for k, r := range m.comments {
		cs = append(cs, commentRow{k[0], k[1], r["thread"].(string), r["text"].(string), r["author_name"].(string), r["mine"] == int64(1),
			r["via"].(string), r["created_at"].(int64), r["updated_at"].(int64), r["deleted"] == int64(1), r["got_at"].(int64)})
	}
	sort.Slice(cs, func(i, j int) bool { return cs[i].Profile+"\x00"+cs[i].ID < cs[j].Profile+"\x00"+cs[j].ID })
	es := []effectRow{}
	for k, r := range m.effects {
		es = append(es, effectRow{k[0], k[1], k[2], r["seq"].(int64), r["payload"].(string), r["created_at"].(int64), r["failures"].(int64)})
	}
	sort.Slice(es, func(i, j int) bool {
		return strings.Join([]string{es[i].Profile, es[i].Kind, es[i].Key}, "\x00") < strings.Join([]string{es[j].Profile, es[j].Kind, es[j].Key}, "\x00")
	})
	return cs, es
}

func TestCommentVectors(t *testing.T) {
	path := "../vectors/comments.json"
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f vfile
	if err := json.Unmarshal(b, &f); err != nil || len(f.Cases) == 0 {
		t.Fatal("no vectors", err)
	}
	for i := range f.Cases {
		c := &f.Cases[i]
		m := newMemDB(t)
		m.load(*c)
		answer, err := Run(m, c.Request)
		gotErr := ""
		if err != nil {
			gotErr = strings.SplitN(err.Error(), ":", 2)[0]
		}
		cs, es := m.rows()
		if *update {
			c.Answer, c.Error, c.CommentsAfter, c.EffectsAfter = answer, gotErr, cs, es
			continue
		}
		if gotErr != c.Error {
			t.Errorf("%s: error %q, want %q", c.About, gotErr, c.Error)
			continue
		}
		if !sameJSON(answer, c.Answer) {
			t.Errorf("%s: answer\n%s\nwant\n%s", c.About, answer, c.Answer)
		}
		if !reflect.DeepEqual(cs, c.CommentsAfter) {
			t.Errorf("%s: comments after\n%+v\nwant\n%+v", c.About, cs, c.CommentsAfter)
		}
		if !reflect.DeepEqual(es, c.EffectsAfter) {
			t.Errorf("%s: effects after\n%+v\nwant\n%+v", c.About, es, c.EffectsAfter)
		}
	}
	if *update {
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false)
		enc.SetIndent("", " ")
		if err := enc.Encode(f); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, buf.Bytes(), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

func sameJSON(a, b []byte) bool {
	var x, y any
	if len(a) == 0 || len(b) == 0 {
		return len(a) == len(b)
	}
	return json.Unmarshal(a, &x) == nil && json.Unmarshal(b, &y) == nil && reflect.DeepEqual(x, y)
}

func TestBadRequests(t *testing.T) {
	m := newMemDB(t)
	for _, req := range []string{`nope`, `{"call":"comments.all","args":{}}`, `{"call":"comments.fly","args":{"profile":"p"}}`,
		`{"call":"comments.restore","args":{"profile":"p","thread":"t","keepIds":false,"newIds":[],"list":[{"id":"a","text":"x"}]}}`} {
		if _, err := Run(m, []byte(req)); err == nil || !strings.HasPrefix(err.Error(), "invalid") {
			t.Errorf("%s: %v", req, err)
		}
	}
	if _, err := Run(m, []byte(`{"call":"comments.all","args":{"profile":"p"}}`)); err != nil {
		t.Error(err)
	}
	_ = fmt.Sprint
}

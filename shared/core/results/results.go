// Package results is what each check-in's times came to (tables slot_result and answer): rang,
// answered, done, skipped or dismissed, with answers, values, how long it took and when it
// changed. It is the Go twin of the Kotlin core's ResultRows. A slot crosses (and travels in
// backups and between your devices) as JSON: {"s", "a", "early", "w", "soft", "v", "rangAt",
// "took"} plus any other keys a newer app wrote, which are kept as they are.
package results

import (
	"bytes"
	"encoding/json"
	"math/big"
	"regexp"
	"sort"
	"strconv"
	"strings"

	"gist.dev/core/dbx"
	"gist.dev/core/jsonx"
	"gist.dev/core/links"
)

// Statuses.
const (
	Rang      = "rang"
	Answered  = "answered"
	Done      = "done"
	Skipped   = "skipped"
	Dismissed = "dismissed"
)

var known = map[string]bool{"s": true, "a": true, "v": true, "early": true, "soft": true, "w": true, "rangAt": true, "took": true}

// Took is how long a time took: seconds to start (if known) and to do its steps.
type Took struct {
	Start *int
	Steps int
}

// Field is one key of a JSON object, in order.
type Field struct {
	Key   string
	Value json.RawMessage
}

// Slot is one time's result.
type Slot struct {
	Status    string
	Answers   map[string]bool
	Early     bool
	Soft      bool
	Values    map[string]string
	RangAt    *int64
	Took      *Took
	ChangedAt *int64
	Extra     []Field // keys this version doesn't know, in their order
}

// Key is where a slot is: check-in, day and time.
type Key struct{ CheckinID, Day, Time string }

// fields reads an object's keys in order; nil when it isn't one.
func fields(m json.RawMessage) []Field {
	d := json.NewDecoder(bytes.NewReader(m))
	d.UseNumber()
	if t, err := d.Token(); err != nil || t != json.Delim('{') {
		return nil
	}
	out := []Field{}
	for d.More() {
		t, err := d.Token()
		if err != nil {
			return nil
		}
		k, _ := t.(string)
		var v json.RawMessage
		if err := d.Decode(&v); err != nil {
			return nil
		}
		// A key twice: the last one wins, where the first was (as org.json does).
		replaced := false
		for i := range out {
			if out[i].Key == k {
				out[i].Value, replaced = v, true
			}
		}
		if !replaced {
			out = append(out, Field{k, v})
		}
	}
	return out
}

func has(o map[string]json.RawMessage, k string) bool { _, ok := o[k]; return ok }

// FromJSON reads a slot as backups and your devices have it (ResultRows.fromJson).
func FromJSON(m json.RawMessage) (Slot, bool) {
	fs := fields(m)
	if fs == nil {
		return Slot{}, false
	}
	o := map[string]json.RawMessage{}
	for _, f := range fs {
		o[f.Key] = f.Value
	}
	s := Slot{Status: jsonx.String(o["s"], Answered), Answers: map[string]bool{}, Values: map[string]string{},
		Early: jsonx.Bool(o["early"], false), Soft: jsonx.Bool(o["soft"], false)}
	for k, v := range jsonx.Object(o["a"]) {
		s.Answers[k] = jsonx.Bool(v, false)
	}
	for k, v := range jsonx.Object(o["v"]) {
		if t, ok := valueText(v); ok {
			s.Values[k] = t
		}
	}
	if has(o, "rangAt") {
		n := jsonx.Long(o["rangAt"], 0)
		s.RangAt = &n
	}
	if t := jsonx.Object(o["took"]); t != nil && has(t, "steps") {
		took := &Took{Steps: jsonx.Int(t["steps"], 0)}
		if has(t, "start") {
			n := jsonx.Int(t["start"], 0)
			took.Start = &n
		}
		s.Took = took
	}
	if has(o, "w") {
		n := jsonx.Long(o["w"], 0)
		s.ChangedAt = &n
	}
	for _, f := range fs {
		if !known[f.Key] {
			s.Extra = append(s.Extra, f)
		}
	}
	return s, true
}

// valueText is a value as Kotlin keeps it: a number in plain form without trailing zeros, text
// as it is; anything else isn't one.
func valueText(v json.RawMessage) (string, bool) {
	t := strings.TrimSpace(string(v))
	if t == "" {
		return "", false
	}
	switch t[0] {
	case '"':
		var s string
		if json.Unmarshal(v, &s) != nil {
			return "", false
		}
		return s, true
	case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9':
		// org.json reads a whole number that fits as a long, anything else as a double.
		if n, err := strconv.ParseInt(t, 10, 64); err == nil {
			return strconv.FormatInt(n, 10), true
		}
		f, err := strconv.ParseFloat(t, 64)
		if err != nil {
			return "", false
		}
		return plain(strconv.FormatFloat(f, 'f', -1, 64)), true
	}
	return "", false
}

var numberRE = regexp.MustCompile(`^[+-]?(\d+\.?\d*|\.\d+)$`)

// CleanNumber is a number typed as text in plain form without trailing zeros (Question.cleanNumber),
// or "" and false.
func CleanNumber(input string) (string, bool) {
	t := strings.ReplaceAll(strings.TrimFunc(input, links.IsKotlinSpace), ",", ".")
	if !numberRE.MatchString(t) {
		return "", false
	}
	return plain(t), true
}

// plain is BigDecimal(t).stripTrailingZeros().toPlainString() for a plain decimal t.
func plain(t string) string {
	r, ok := new(big.Rat).SetString(strings.TrimPrefix(t, "+"))
	if !ok {
		return t
	}
	if r.IsInt() {
		return r.Num().String()
	}
	s := r.FloatString(len(t))
	s = strings.TrimRight(s, "0")
	return strings.TrimSuffix(s, ".")
}

// ToJSON writes a slot as backups and your devices have it (ResultRows.toJson).
func ToJSON(s Slot) json.RawMessage {
	var b bytes.Buffer
	b.WriteByte('{')
	first := true
	put := func(k string, v []byte) {
		if !first {
			b.WriteByte(',')
		}
		first = false
		kb, _ := json.Marshal(k)
		b.Write(kb)
		b.WriteByte(':')
		b.Write(v)
	}
	m := func(v any) []byte { x, _ := json.Marshal(v); return x }
	for _, f := range s.Extra {
		if !known[f.Key] {
			put(f.Key, f.Value)
		}
	}
	answers := map[string]bool{}
	for k, v := range s.Answers {
		answers[k] = v
	}
	put("s", m(s.Status))
	put("a", m(answers))
	put("early", m(s.Early))
	if s.ChangedAt != nil {
		put("w", m(*s.ChangedAt))
	}
	if s.Soft {
		put("soft", m(true))
	}
	if len(s.Values) > 0 {
		keys := make([]string, 0, len(s.Values))
		for k := range s.Values {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		var v bytes.Buffer
		v.WriteByte('{')
		for i, k := range keys {
			if i > 0 {
				v.WriteByte(',')
			}
			v.Write(m(k))
			v.WriteByte(':')
			if n, ok := CleanNumber(s.Values[k]); ok && n == s.Values[k] {
				v.WriteString(n) // numbers stay numbers (a backup reads weight: 182.4)
			} else {
				v.Write(m(s.Values[k]))
			}
		}
		v.WriteByte('}')
		put("v", v.Bytes())
	}
	if s.RangAt != nil {
		put("rangAt", m(*s.RangAt))
	}
	if s.Took != nil {
		t := map[string]int{"steps": s.Took.Steps}
		if s.Took.Start != nil {
			t["start"] = *s.Took.Start
		}
		put("took", m(t))
	}
	b.WriteByte('}')
	return b.Bytes()
}

func extraText(fs []Field) any {
	var b bytes.Buffer
	n := 0
	b.WriteByte('{')
	for _, f := range fs {
		if known[f.Key] {
			continue
		}
		if n > 0 {
			b.WriteByte(',')
		}
		n++
		k, _ := json.Marshal(f.Key)
		b.Write(k)
		b.WriteByte(':')
		var c bytes.Buffer
		if json.Compact(&c, f.Value) == nil {
			b.Write(c.Bytes())
		} else {
			b.Write(f.Value)
		}
	}
	b.WriteByte('}')
	if n == 0 {
		return nil
	}
	return b.String()
}

func bit(b bool) int64 {
	if b {
		return 1
	}
	return 0
}

func ptr[T any](p *T) any {
	if p == nil {
		return nil
	}
	return *p
}

// Put writes the slot at k (replacing it and its answers).
func Put(db dbx.DB, profile string, k Key, s Slot) error {
	stmts := []dbx.Stmt{
		{SQL: "DELETE FROM slot_result WHERE profile_id = ? AND checkin_id = ? AND day = ? AND time = ?",
			Args: []dbx.Value{profile, k.CheckinID, k.Day, k.Time}},
		{SQL: "DELETE FROM answer WHERE profile_id = ? AND checkin_id = ? AND day = ? AND time = ?",
			Args: []dbx.Value{profile, k.CheckinID, k.Day, k.Time}},
	}
	var start, steps any
	if s.Took != nil {
		start, steps = ptr(s.Took.Start), int64(s.Took.Steps)
	}
	stmts = append(stmts, dbx.Stmt{
		SQL: "INSERT INTO slot_result (profile_id, checkin_id, day, time, status, early, soft, rang_at, took_start_s, took_steps_s, changed_at, extra) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
		Args: []dbx.Value{profile, k.CheckinID, k.Day, k.Time, s.Status, bit(s.Early), bit(s.Soft), ptr(s.RangAt), toValue(start), steps,
			ptr(s.ChangedAt), extraText(s.Extra)}})
	qs := map[string]bool{}
	for q := range s.Answers {
		qs[q] = true
	}
	for q := range s.Values {
		qs[q] = true
	}
	ids := make([]string, 0, len(qs))
	for q := range qs {
		ids = append(ids, q)
	}
	sort.Strings(ids)
	for _, q := range ids {
		var yes, val any
		if a, ok := s.Answers[q]; ok {
			yes = bit(a)
		}
		if v, ok := s.Values[q]; ok {
			val = v
		}
		stmts = append(stmts, dbx.Stmt{
			SQL:  "INSERT INTO answer (profile_id, checkin_id, day, time, question_id, yes_no, value) VALUES (?, ?, ?, ?, ?, ?, ?)",
			Args: []dbx.Value{profile, k.CheckinID, k.Day, k.Time, q, yes, val}})
	}
	_, err := db.Batch(stmts)
	return err
}

func toValue(v any) any {
	if i, ok := v.(int); ok {
		return int64(i)
	}
	return v
}

// Scope picks slots: a check-in, a day and a time, each optional ("" for any).
type Scope struct{ CheckinID, Day, Time string }

func (s Scope) where(profile string) (string, []dbx.Value) {
	w := "profile_id = ?"
	args := []dbx.Value{profile}
	for _, c := range []struct{ col, v string }{{"checkin_id", s.CheckinID}, {"day", s.Day}, {"time", s.Time}} {
		if c.v != "" {
			w += " AND " + c.col + " = ?"
			args = append(args, c.v)
		}
	}
	return w, args
}

// Delete deletes the slots in scope (and their answers).
func Delete(db dbx.DB, profile string, s Scope) error {
	w, args := s.where(profile)
	_, err := db.Batch([]dbx.Stmt{{SQL: "DELETE FROM answer WHERE " + w, Args: args}, {SQL: "DELETE FROM slot_result WHERE " + w, Args: args}})
	return err
}

func num(v dbx.Value) (int64, bool) {
	switch n := v.(type) {
	case int64:
		return n, true
	case float64:
		return int64(n), true
	}
	return 0, false
}

// Query is the slots in scope: check-in → day → time → slot.
func Query(db dbx.DB, profile string, s Scope) (map[string]map[string]map[string]Slot, error) {
	w, args := s.where(profile)
	answers, err := db.Query("SELECT * FROM answer WHERE "+w, args...)
	if err != nil {
		return nil, err
	}
	type ab struct {
		a map[string]bool
		v map[string]string
	}
	byKey := map[Key]*ab{}
	str := func(r dbx.Row, k string) string { v, _ := r[k].(string); return v }
	for _, r := range answers {
		k := Key{str(r, "checkin_id"), str(r, "day"), str(r, "time")}
		x := byKey[k]
		if x == nil {
			x = &ab{map[string]bool{}, map[string]string{}}
			byKey[k] = x
		}
		q := str(r, "question_id")
		if n, ok := num(r["yes_no"]); ok {
			x.a[q] = n != 0
		}
		if v, ok := r["value"].(string); ok {
			x.v[q] = v
		}
	}
	rows, err := db.Query("SELECT * FROM slot_result WHERE "+w, args...)
	if err != nil {
		return nil, err
	}
	out := map[string]map[string]map[string]Slot{}
	for _, r := range rows {
		k := Key{str(r, "checkin_id"), str(r, "day"), str(r, "time")}
		e, _ := num(r["early"])
		so, _ := num(r["soft"])
		s := Slot{Status: str(r, "status"), Answers: map[string]bool{}, Values: map[string]string{}, Early: e != 0, Soft: so != 0}
		if x := byKey[k]; x != nil {
			s.Answers, s.Values = x.a, x.v
		}
		if n, ok := num(r["rang_at"]); ok {
			s.RangAt = &n
		}
		if steps, ok := num(r["took_steps_s"]); ok {
			t := &Took{Steps: int(steps)}
			if st, ok := num(r["took_start_s"]); ok {
				i := int(st)
				t.Start = &i
			}
			s.Took = t
		}
		if n, ok := num(r["changed_at"]); ok {
			s.ChangedAt = &n
		}
		if x, ok := r["extra"].(string); ok {
			s.Extra = fields(json.RawMessage(x))
		}
		if out[k.CheckinID] == nil {
			out[k.CheckinID] = map[string]map[string]Slot{}
		}
		if out[k.CheckinID][k.Day] == nil {
			out[k.CheckinID][k.Day] = map[string]Slot{}
		}
		out[k.CheckinID][k.Day][k.Time] = s
	}
	return out, nil
}

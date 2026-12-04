package dbx

import (
	"errors"
	"math"
	"reflect"
	"strings"
	"testing"
)

func TestValuesRoundTrip(t *testing.T) {
	b, err := EncodeValues(Values)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), `9007199254740993`) || !strings.Contains(string(b), `{"real":2}`) || !strings.Contains(string(b), `{"blob":"AAH/"}`) {
		t.Errorf("encoded %s", b)
	}
	back, err := DecodeValues(b)
	if err != nil {
		t.Fatal(err)
	}
	for i := range Values {
		if !same(back[i], Values[i]) {
			t.Errorf("%d: %#v, want %#v", i, back[i], Values[i])
		}
	}
	if v, _ := DecodeValues([]byte(`[1.5, 7, "7", null]`)); !reflect.DeepEqual(v, []Value{1.5, int64(7), "7", nil}) {
		t.Errorf("plain numbers: %#v", v)
	}
	if _, err := EncodeValues([]Value{struct{}{}}); err == nil {
		t.Error("a struct was accepted")
	}
	if _, err := DecodeValues([]byte(`[{"what":1}]`)); err == nil {
		t.Error("an unknown object was accepted")
	}
	if v, _ := DecodeValues([]byte(`[9223372036854775807]`)); v[0] != int64(math.MaxInt64) {
		t.Error("the largest whole number")
	}
}

func TestRowsRoundTrip(t *testing.T) {
	rows := []Row{{"a": int64(1), "b": "x", "c": nil, "d": []byte{1}, "e": 0.25}}
	b, err := EncodeRows(rows)
	if err != nil {
		t.Fatal(err)
	}
	back, err := DecodeRows(b)
	if err != nil || len(back) != 1 || back[0]["a"] != int64(1) || back[0]["e"] != 0.25 || back[0]["c"] != nil || !same(back[0]["d"], []byte{1}) {
		t.Errorf("%s -> %#v %v", b, back, err)
	}
}

// recording is a DB that remembers its statements and fails the ones containing "fail".
type recording struct{ log []string }

func (r *recording) Query(sql string, args ...Value) ([]Row, error) {
	r.log = append(r.log, sql)
	return nil, nil
}
func (r *recording) Exec(sql string, args ...Value) (int64, error) {
	r.log = append(r.log, sql)
	if strings.Contains(sql, "fail") {
		return 0, errors.New("UNIQUE constraint failed")
	}
	return 1, nil
}
func (r *recording) Batch(stmts []Stmt) (int64, error) { return 0, nil }

func TestSavepoint(t *testing.T) {
	r := &recording{}
	err := Savepoint(r, "s", func() error { _, err := r.Exec("INSERT fail"); return err })
	if err == nil || Category(err) != "conflict" {
		t.Errorf("error %v", err)
	}
	if want := []string{"SAVEPOINT s", "INSERT fail", "ROLLBACK TO s", "RELEASE s"}; !reflect.DeepEqual(r.log, want) {
		t.Errorf("%v, want %v", r.log, want)
	}
	r = &recording{}
	if err := Savepoint(r, "s", func() error { return nil }); err != nil || !reflect.DeepEqual(r.log, []string{"SAVEPOINT s", "RELEASE s"}) {
		t.Errorf("%v %v", r.log, err)
	}
	if Category(errors.New("disk I/O error")) != "internal" {
		t.Error("Category")
	}
}

func TestAReportWithNoProblemsHasAnEmptyList(t *testing.T) {
	r := Trial(&recording{}, func() int64 { return 1 })
	if r.Problems == nil {
		t.Error("nil problems would cross as null")
	}
}

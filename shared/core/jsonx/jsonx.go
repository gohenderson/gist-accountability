// Package jsonx reads the apps' stored JSON the way org.json's opt… calls do: field by field,
// each with a default, so one field of the wrong type doesn't spoil the rest, and numbers and
// text standing in for each other where org.json allows it.
package jsonx

import (
	"encoding/json"
	"math"
	"strconv"
	"strings"
)

// Object is a JSON object's fields, or nil when m isn't an object.
func Object(m json.RawMessage) map[string]json.RawMessage {
	var f map[string]json.RawMessage
	if len(m) == 0 || json.Unmarshal(m, &f) != nil {
		return nil
	}
	return f
}

// Array is a JSON array's items, or nil when m isn't an array.
func Array(m json.RawMessage) []json.RawMessage {
	var a []json.RawMessage
	if len(m) == 0 || json.Unmarshal(m, &a) != nil {
		return nil
	}
	return a
}

// IsNull: missing or JSON null.
func IsNull(m json.RawMessage) bool {
	return len(m) == 0 || strings.TrimSpace(string(m)) == "null"
}

// String is text, or a number or true/false as written; def when missing, null or anything
// else (org.json's optString).
func String(m json.RawMessage, def string) string {
	var s string
	if IsNull(m) {
		return def // json.org's optString; Android's would say "null"
	}
	if json.Unmarshal(m, &s) == nil {
		return s
	}
	t := strings.TrimSpace(string(m))
	var f float64
	if t == "true" || t == "false" || json.Unmarshal(m, &f) == nil {
		return t
	}
	return def
}

// Bool is true/false, or the text "true"/"false" in any case; def otherwise.
func Bool(m json.RawMessage, def bool) bool {
	if IsNull(m) {
		return def
	}
	var b bool
	if len(m) > 0 && json.Unmarshal(m, &b) == nil {
		return b
	}
	var s string
	if len(m) > 0 && json.Unmarshal(m, &s) == nil {
		switch strings.ToLower(s) {
		case "true":
			return true
		case "false":
			return false
		}
	}
	return def
}

// Double is a number, or text holding one.
func Double(m json.RawMessage) (float64, bool) {
	if IsNull(m) {
		return 0, false
	}
	var f float64
	if len(m) > 0 && json.Unmarshal(m, &f) == nil {
		return f, true
	}
	var s string
	if len(m) > 0 && json.Unmarshal(m, &s) == nil {
		if f, err := strconv.ParseFloat(strings.TrimSpace(s), 64); err == nil {
			return f, true
		}
	}
	return 0, false
}

// Int is a number (cut toward zero, held to 32 bits as Java's (int) does) or text holding one;
// def otherwise.
func Int(m json.RawMessage, def int) int {
	if IsNull(m) {
		return def
	}
	if n, err := strconv.ParseInt(strings.TrimSpace(string(m)), 10, 64); err == nil {
		return clamp32(float64(n))
	}
	if f, ok := Double(m); ok {
		return clamp32(f)
	}
	return def
}

// Long is a whole number (64 bits; a larger or fractional one cut as Java's (long) does) or
// text holding one; def otherwise.
func Long(m json.RawMessage, def int64) int64 {
	if IsNull(m) {
		return def
	}
	if n, err := strconv.ParseInt(strings.TrimSpace(string(m)), 10, 64); err == nil {
		return n
	}
	var s string
	if len(m) > 0 && json.Unmarshal(m, &s) == nil {
		if n, err := strconv.ParseInt(strings.TrimSpace(s), 10, 64); err == nil {
			return n
		}
	}
	if f, ok := Double(m); ok {
		switch {
		case math.IsNaN(f):
			return 0
		case f >= math.MaxInt64:
			return math.MaxInt64
		case f <= math.MinInt64:
			return math.MinInt64
		}
		return int64(f)
	}
	return def
}

func clamp32(f float64) int {
	switch {
	case math.IsNaN(f):
		return 0
	case f >= math.MaxInt32:
		return math.MaxInt32
	case f <= math.MinInt32:
		return math.MinInt32
	}
	return int(f)
}

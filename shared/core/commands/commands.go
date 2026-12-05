// Package commands is the core's calls that read and write the database (G2 on): one request,
// {"call", "args"}, in a transaction the app opened, and its answer, both JSON. One entry point
// keeps the facades small as calls are added (CONTRACT.md, "Calls on the database").
package commands

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"gist.dev/core/backup"
	"gist.dev/core/checkins"
	"gist.dev/core/comments"
	"gist.dev/core/dbx"
	"gist.dev/core/ids"
	"gist.dev/core/model"
	"gist.dev/core/profiles"
	"gist.dev/core/results"
	"gist.dev/core/settings"
)

// ErrInvalid marks a request the core can't read (the facade answers "invalid:").
var ErrInvalid = errors.New("invalid")

func invalid(f string, a ...any) error {
	return fmt.Errorf("%w: "+f, append([]any{ErrInvalid}, a...)...)
}

type request struct {
	Call string          `json:"call"`
	Args json.RawMessage `json:"args"`
}

// args is every call's arguments; each call reads the ones it takes.
type args struct {
	Profile *string         `json:"profile"`
	Thread  string          `json:"thread"`
	ID      string          `json:"id"`
	Text    string          `json:"text"`
	Name    string          `json:"name"`
	Now     int64           `json:"now"`
	List    json.RawMessage `json:"list"`
	KeepIDs bool            `json:"keepIds"`
	NewIDs  []string        `json:"newIds"`
	Items   [][2]string     `json:"items"`
	Gone    []string        `json:"gone"`
	LinkID  string          `json:"linkId"`
	Shared  []string        `json:"shared"`
	MyName  string          `json:"myName"`
	Checkin string          `json:"checkinId"`
	Day     string          `json:"day"`
	Time    string          `json:"time"`
	Slots   []slotAt        `json:"slots"`
	Replace string          `json:"replace"`
	// checkins.write: the list (canonical check-ins), pending.write and deleted.write: theirs.
	Checkins []json.RawMessage    `json:"checkins"`
	Pending  []checkins.Pending   `json:"pending"`
	Deleted  [][2]json.RawMessage `json:"deleted"`
	// settings.load and settings.commit.
	// profiles.* and state.*: a profile's id and name, a device-wide key and value.
	ProfileID string  `json:"profileId"`
	Key       string  `json:"key"`
	Value     *string `json:"value"`
	// backup.*: what to export or import, the file's JSON and its check-ins.
	Choices    []backup.Choice       `json:"choices"`
	ExportedAt string                `json:"exportedAt"`
	Root       json.RawMessage       `json:"root"`
	File       []json.RawMessage     `json:"file"`
	Local      []json.RawMessage     `json:"local"`
	Imports    []backup.ImportChoice `json:"imports"`
	NS         string                `json:"ns"`
	Clear      bool                  `json:"clear"`
	Puts       []settingAt           `json:"puts"`
}

// settingAt is one setting change: a type and value, or no type to remove the key.
type settingAt struct {
	Key   string          `json:"key"`
	Type  string          `json:"type"`
	Value json.RawMessage `json:"value"`
}

type settingAnswer struct {
	Type  string `json:"type"`
	Value any    `json:"value"`
}

func (s settingAt) put() (settings.Put, error) {
	if s.Type == "" {
		return settings.Put{Key: s.Key}, nil
	}
	v := settings.Value{Type: s.Type}
	var err error
	switch s.Type {
	case settings.Int, settings.Long:
		var n int64
		err = json.Unmarshal(s.Value, &n)
		v.Value = n
	case settings.Bool:
		var b bool
		err = json.Unmarshal(s.Value, &b)
		v.Value = b
	case settings.Float, settings.String:
		var t string
		err = json.Unmarshal(s.Value, &t)
		v.Value = t
	case settings.Set:
		var l []string
		err = json.Unmarshal(s.Value, &l)
		v.Value = l
	default:
		return settings.Put{}, invalid("settings.commit: %s: unknown type %q", s.Key, s.Type)
	}
	if err != nil {
		return settings.Put{}, invalid("settings.commit: %s: %v", s.Key, err)
	}
	return settings.Put{Key: s.Key, Value: &v}, nil
}

// newID is an id for a step or question saved without one (the apps always send them).
func newID() string { id, _ := ids.New(); return id }

// checkinJSON is a check-in in its canonical form, with backlogAt also kept for one that isn't
// a task (the database keeps it; the stored form drops it).
func checkinJSON(c model.Checkin) (json.RawMessage, error) { return checkins.EncodeForDB(c) }

// slotAt is a slot and where it goes.
type slotAt struct {
	Checkin string          `json:"checkinId"`
	Day     string          `json:"day"`
	Time    string          `json:"time"`
	Slot    json.RawMessage `json:"slot"`
}

// slotsAnswer is check-in → day → time → slot, each slot in its JSON form.
type slotsAnswer map[string]map[string]map[string]results.Slot

func (s slotsAnswer) MarshalJSON() ([]byte, error) {
	out := map[string]map[string]map[string]json.RawMessage{}
	for id, days := range s {
		out[id] = map[string]map[string]json.RawMessage{}
		for day, times := range days {
			out[id][day] = map[string]json.RawMessage{}
			for t, slot := range times {
				out[id][day][t] = results.ToJSON(slot)
			}
		}
	}
	return json.Marshal(out)
}

func kvs(items [][2]string) []comments.KV {
	out := make([]comments.KV, len(items))
	for i, it := range items {
		out[i] = comments.KV{Key: it[0], Text: it[1]}
	}
	return out
}

type taken struct {
	News    []comments.Comment `json:"news"`
	Changed bool               `json:"changed"`
}

// Calls lists the calls Run knows.
var Calls = []string{
	"comments.all", "comments.on", "comments.get", "comments.add", "comments.edit", "comments.delete",
	"comments.restore", "comments.takeDeviceItems", "comments.linkItems", "comments.takeLinkItems",
	"results.query", "results.put", "results.delete",
	"checkins.read", "checkins.write", "pending.read", "pending.write", "deleted.read", "deleted.write",
	"checkins.save", "settings.load", "settings.commit",
	"profiles.all", "profiles.add", "profiles.rename", "profiles.delete", "profiles.current", "profiles.setCurrent",
	"state.get", "state.set",
	"backup.export", "backup.parse", "backup.plan",
}

func parseAll(call string, raws []json.RawMessage) ([]model.Checkin, error) {
	out := make([]model.Checkin, 0, len(raws))
	for i, raw := range raws {
		c, err := model.Parse(raw, newID)
		if err != nil {
			return nil, invalid("%s: check-in %d: %v", call, i, err)
		}
		out = append(out, c)
	}
	return out, nil
}

func encodeAll(list []model.Checkin) ([]json.RawMessage, error) {
	out := make([]json.RawMessage, 0, len(list))
	for _, c := range list {
		b, err := model.Encode(c)
		if err != nil {
			return nil, err
		}
		out = append(out, b)
	}
	return out, nil
}

// deviceWide calls aren't about one profile (no "profile" argument).
func deviceWide(call string) bool {
	return strings.HasPrefix(call, "profiles.") || strings.HasPrefix(call, "state.")
}

// Run runs one request on db and returns its answer.
func Run(db dbx.DB, req []byte) ([]byte, error) {
	var r request
	if err := json.Unmarshal(req, &r); err != nil {
		return nil, invalid("not a request")
	}
	var a args
	if len(r.Args) > 0 {
		if err := json.Unmarshal(r.Args, &a); err != nil {
			return nil, invalid("%s: arguments: %v", r.Call, err)
		}
	}
	if deviceWide(r.Call) {
		return runDeviceWide(db, r.Call, a)
	}
	if a.Profile == nil {
		return nil, invalid("%s: no profile", r.Call)
	}
	p := *a.Profile
	var out any
	var err error
	switch r.Call {
	case "comments.all":
		out, err = comments.All(db, p)
	case "comments.on":
		out, err = comments.On(db, p, a.Thread)
	case "comments.get":
		out, err = comments.Get(db, p, a.ID)
	case "comments.add":
		out, err = comments.Add(db, p, a.Thread, a.Text, a.ID, a.Name, a.Now)
	case "comments.edit":
		out, err = comments.Edit(db, p, a.ID, a.Text, a.Now)
	case "comments.delete":
		out, err = comments.Delete(db, p, a.ID, a.Now)
	case "comments.restore":
		out, err = comments.Restore(db, p, a.Thread, a.List, a.KeepIDs, a.NewIDs, a.Now)
		if err != nil && comments.IsInvalid(err) {
			return nil, invalid("%v", err)
		}
	case "comments.takeDeviceItems":
		news, changed, e := comments.TakeDeviceItems(db, p, kvs(a.Items), a.Gone, a.Now)
		out, err = taken{news, changed}, e
	case "comments.linkItems":
		out, err = comments.LinkItems(db, p, a.LinkID, a.Shared, a.MyName)
	case "comments.takeLinkItems":
		news, changed, e := comments.TakeLinkItems(db, p, a.LinkID, kvs(a.Items), a.Shared, a.Now)
		out, err = taken{news, changed}, e
	case "results.query":
		q, e := results.Query(db, p, results.Scope{CheckinID: a.Checkin, Day: a.Day, Time: a.Time})
		out, err = slotsAnswer(q), e
	case "results.put":
		if a.Replace != "" {
			if err := results.Delete(db, p, results.Scope{CheckinID: a.Replace}); err != nil {
				return nil, err
			}
		}
		for _, s := range a.Slots {
			slot, ok := results.FromJSON(s.Slot)
			if !ok || s.Checkin == "" || s.Day == "" || s.Time == "" {
				return nil, invalid("results.put: a slot at %s %s %s", s.Checkin, s.Day, s.Time)
			}
			if err := results.Put(db, p, results.Key{CheckinID: s.Checkin, Day: s.Day, Time: s.Time}, slot); err != nil {
				return nil, err
			}
		}
	case "results.delete":
		if a.Checkin == "" {
			return nil, invalid("results.delete: no check-in")
		}
		err = results.Delete(db, p, results.Scope{CheckinID: a.Checkin, Day: a.Day, Time: a.Time})
	case "checkins.read":
		list, e := checkins.Read(db, p)
		if e != nil {
			return nil, e
		}
		raw := make([]json.RawMessage, 0, len(list))
		for _, c := range list {
			b, e := checkinJSON(c)
			if e != nil {
				return nil, e
			}
			raw = append(raw, b)
		}
		out = raw
	case "checkins.write":
		list := make([]model.Checkin, 0, len(a.Checkins))
		for i, raw := range a.Checkins {
			c, e := model.Parse(raw, newID)
			if e != nil {
				return nil, invalid("checkins.write: check-in %d: %v", i, e)
			}
			list = append(list, c)
		}
		err = checkins.Write(db, p, list, a.Gone)
	case "checkins.save":
		list := make([]model.Checkin, 0, len(a.Checkins))
		for i, raw := range a.Checkins {
			c, e := model.Parse(raw, newID)
			if e != nil {
				return nil, invalid("checkins.save: check-in %d: %v", i, e)
			}
			list = append(list, c)
		}
		saved, e := checkins.Save(db, p, list, a.Now)
		if e != nil {
			return nil, e
		}
		raw := make([]json.RawMessage, 0, len(saved))
		for _, c := range saved {
			b, e := checkinJSON(c)
			if e != nil {
				return nil, e
			}
			raw = append(raw, b)
		}
		out = raw
	case "settings.load":
		m, e := settings.Load(db, p, a.NS)
		answer := map[string]settingAnswer{}
		for k, v := range m {
			answer[k] = settingAnswer{v.Type, v.Value}
		}
		out, err = answer, e
	case "settings.commit":
		puts := make([]settings.Put, 0, len(a.Puts))
		for _, s := range a.Puts {
			x, e := s.put()
			if e != nil {
				return nil, e
			}
			puts = append(puts, x)
		}
		err = settings.Commit(db, p, a.NS, a.Clear, puts)
		var bad settings.Invalid
		if errors.As(err, &bad) {
			return nil, invalid("%v", err)
		}
	case "backup.export":
		b, e := backup.Export(db, p, a.Choices, a.MyName, a.ExportedAt)
		if e != nil {
			return nil, e
		}
		return b, nil
	case "backup.parse":
		c, problem, detail := backup.Parse(a.Root, newID)
		if problem != "" {
			out = map[string]string{"problem": string(problem), "detail": detail}
			break
		}
		list, e := encodeAll(c.Checkins)
		if e != nil {
			return nil, e
		}
		out = map[string]any{"checkins": list, "entries": c.Entries, "comments": c.Comments}
	case "backup.plan":
		local, e := parseAll(r.Call, a.Local)
		if e != nil {
			return nil, e
		}
		file, e := parseAll(r.Call, a.File)
		if e != nil {
			return nil, e
		}
		out = backup.Plan(local, file, a.Imports, a.NewIDs)
	case "pending.read":
		out, err = checkins.ReadPending(db, p)
	case "pending.write":
		err = checkins.WritePending(db, p, a.Pending)
	case "deleted.read":
		out, err = checkins.ReadDeleted(db, p)
	case "deleted.write":
		list := make([]checkins.Deleted, 0, len(a.Deleted))
		for _, d := range a.Deleted {
			var id string
			var at int64
			if json.Unmarshal(d[0], &id) != nil || json.Unmarshal(d[1], &at) != nil {
				return nil, invalid("deleted.write: [id, when]")
			}
			list = append(list, checkins.Deleted{ID: id, At: at})
		}
		err = checkins.WriteDeleted(db, p, list)
	default:
		return nil, invalid("unknown call %q", r.Call)
	}
	if err != nil {
		return nil, err
	}
	return json.Marshal(out)
}

func runDeviceWide(db dbx.DB, call string, a args) ([]byte, error) {
	var out any
	var err error
	switch call {
	case "profiles.all":
		out, err = profiles.All(db)
	case "profiles.add":
		if a.ProfileID == "" {
			return nil, invalid("profiles.add: no id")
		}
		out, err = profiles.Add(db, a.ProfileID, a.Name)
	case "profiles.rename":
		err = profiles.Rename(db, a.ProfileID, a.Name)
	case "profiles.delete":
		err = profiles.Delete(db, a.ProfileID)
	case "profiles.current":
		out, err = profiles.Current(db)
	case "profiles.setCurrent":
		err = profiles.SetCurrent(db, a.ProfileID)
	case "state.get":
		v, ok, e := profiles.State(db, a.Key)
		if ok {
			out = v
		}
		err = e
	case "state.set":
		err = profiles.SetState(db, a.Key, a.Value)
	default:
		return nil, invalid("unknown call %q", call)
	}
	if err != nil {
		return nil, err
	}
	return json.Marshal(out)
}

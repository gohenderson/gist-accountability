// Package backup is Gist's backup files as data: what goes into one (Export), checking one
// that's being imported (Parse), and which check-in each chosen one becomes here (Plan). The
// Go twin of the Kotlin core's Backup, without what stays in the apps: the YAML around the
// data, the photos, videos and clips (files on the phone), messages for people, and setting
// alarms. The file's shape is in android/core Backup.kt.
package backup

import (
	"bytes"
	"encoding/json"
	"sort"

	"gist.dev/core/checkins"
	"gist.dev/core/comments"
	"gist.dev/core/dbx"
	"gist.dev/core/grouping"
	"gist.dev/core/jsonx"
	"gist.dev/core/model"
	"gist.dev/core/plan"
	"gist.dev/core/results"
)

const (
	Format = "gist-backup"
	// Version 6: notes and comments; 5: tasks, "once" and pick-tasks; 4: anything else.
	Version             = 6
	VersionWithTasks    = 5
	VersionWithoutTasks = 4
	MinVersion          = 3
)

// Choice is one check-in to export (or import) and whether its history and comments go too.
type Choice struct {
	CheckinID   string `json:"checkinId"`
	WithHistory bool   `json:"withHistory"`
}

// field and object: JSON keys in order.
type field struct {
	k string
	v any
}
type object []field

func (o object) MarshalJSON() ([]byte, error) {
	var b bytes.Buffer
	b.WriteByte('{')
	for i, f := range o {
		if i > 0 {
			b.WriteByte(',')
		}
		k, _ := json.Marshal(f.k)
		b.Write(k)
		b.WriteByte(':')
		v, err := marshal(f.v)
		if err != nil {
			return nil, err
		}
		b.Write(v)
	}
	b.WriteByte('}')
	return b.Bytes(), nil
}

func marshal(v any) ([]byte, error) {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	if err := e.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimRight(b.Bytes(), "\n"), nil
}

func once(r *plan.Repeat) bool { return r != nil && r.Kind == plan.Once }

func needsVersion5(c model.Checkin) bool {
	if c.Task || once(&c.Repeat) {
		return true
	}
	for _, t := range c.Times {
		if once(t.Days) {
			return true
		}
	}
	for _, e := range c.Events {
		if once(&e.Days) {
			return true
		}
	}
	for _, s := range c.Steps {
		if s.Kind == model.PickTasks {
			return true
		}
	}
	return false
}

// ThreadOf is a check-in's comment thread: the connection's item for one you added, else its id.
func ThreadOf(c model.Checkin) string {
	if c.LinkedFrom != "" {
		return c.LinkedFrom
	}
	return c.ID
}

// Export is the backup of profile's chosen check-ins as a JSON object without its media:
// {format, version, exportedAt, checkins, entries, comments?}. The app adds "media" after
// "entries" and writes it as YAML. myName signs your comments.
func Export(db dbx.DB, profile string, choices []Choice, myName, exportedAt string) ([]byte, error) {
	chosen := map[string]Choice{}
	for _, c := range choices {
		chosen[c.CheckinID] = c
	}
	all, err := checkins.Read(db, profile)
	if err != nil {
		return nil, err
	}
	var list []model.Checkin
	for _, c := range all {
		if _, ok := chosen[c.ID]; ok {
			list = append(list, c)
		}
	}
	entries := map[string]map[string]json.RawMessage{} // day → check-in → times
	stored := []json.RawMessage{}
	commentsOut := object{}
	version := VersionWithoutTasks
	for _, c := range list {
		b, err := model.Encode(c)
		if err != nil {
			return nil, err
		}
		stored = append(stored, b)
		if c.Note || c.SeeNote != "" {
			version = Version
		} else if version < VersionWithTasks && needsVersion5(c) {
			version = VersionWithTasks
		}
		if !chosen[c.ID].WithHistory {
			continue
		}
		q, err := results.Query(db, profile, results.Scope{CheckinID: c.ID})
		if err != nil {
			return nil, err
		}
		for day, times := range q[c.ID] {
			keys := make([]string, 0, len(times))
			for t := range times {
				keys = append(keys, t)
			}
			sort.Strings(keys)
			o := object{}
			for _, t := range keys {
				o = append(o, field{t, results.ToJSON(times[t])})
			}
			raw, err := marshal(o)
			if err != nil {
				return nil, err
			}
			if entries[day] == nil {
				entries[day] = map[string]json.RawMessage{}
			}
			entries[day][c.ID] = raw
		}
		on, err := comments.On(db, profile, ThreadOf(c))
		if err != nil {
			return nil, err
		}
		if len(on) > 0 {
			l := []object{}
			for _, x := range on {
				name := x.Name
				if x.Mine {
					name = myName
				}
				l = append(l, object{{"id", x.ID}, {"text", x.Text}, {"name", name}, {"mine", x.Mine}, {"via", x.Via},
					{"at", x.At}, {"updatedAt", x.UpdatedAt}})
			}
			commentsOut = append(commentsOut, field{c.ID, l})
			version = Version
		}
	}
	days := make([]string, 0, len(entries))
	for d := range entries {
		days = append(days, d)
	}
	sort.Strings(days)
	entriesOut := object{}
	for _, d := range days {
		ids := make([]string, 0, len(entries[d]))
		for id := range entries[d] {
			ids = append(ids, id)
		}
		sort.Strings(ids)
		o := object{}
		for _, id := range ids {
			o = append(o, field{id, entries[d][id]})
		}
		entriesOut = append(entriesOut, field{d, o})
	}
	root := object{{"format", Format}, {"version", version}, {"exportedAt", exportedAt}, {"checkins", stored}, {"entries", entriesOut}}
	if len(commentsOut) > 0 {
		root = append(root, field{"comments", commentsOut})
	}
	return marshal(root)
}

// Problem is why a file can't be imported; the app words it for people.
type Problem string

const (
	NotBackup  Problem = "notBackup"
	Newer      Problem = "newer"
	Older      Problem = "older"
	Duplicates Problem = "duplicates"
	Damaged    Problem = "damaged"
)

// Contents is what a backup holds (without its media, which the app reads).
type Contents struct {
	Checkins []model.Checkin
	Entries  map[string]map[string]json.RawMessage // day → check-in → times
	Comments map[string][]json.RawMessage          // check-in → its comments
}

// Parse reads and checks a backup's JSON (the app converts the YAML). The problem is "" when
// it can be imported. newID makes ids for steps and questions saved without one.
func Parse(root json.RawMessage, newID func() string) (Contents, Problem, string) {
	o := jsonx.Object(root)
	if o == nil || jsonx.String(o["format"], "") != Format {
		return Contents{}, NotBackup, ""
	}
	v := jsonx.Int(o["version"], 0)
	if v > Version {
		return Contents{}, Newer, ""
	}
	if v < MinVersion {
		return Contents{}, Older, ""
	}
	var arr []json.RawMessage
	if json.Unmarshal(o["checkins"], &arr) != nil || arr == nil {
		return Contents{}, Damaged, "no check-ins"
	}
	c := Contents{Entries: map[string]map[string]json.RawMessage{}, Comments: map[string][]json.RawMessage{}}
	seen := map[string]bool{}
	for i, raw := range arr {
		x, err := model.Parse(raw, newID)
		if err != nil {
			return Contents{}, Damaged, "check-in " + itoa(i)
		}
		c.Checkins = append(c.Checkins, x)
		seen[x.ID] = true
	}
	if len(seen) != len(c.Checkins) {
		return Contents{}, Duplicates, ""
	}
	if e, ok := o["entries"]; ok && !jsonx.IsNull(e) {
		days := jsonx.Object(e)
		if days == nil {
			days = map[string]json.RawMessage{} // optJSONObject: not an object reads as none
		}
		for day, raw := range days {
			byCheckin := jsonx.Object(raw)
			if byCheckin == nil {
				return Contents{}, Damaged, "entries on " + day
			}
			c.Entries[day] = byCheckin
		}
	}
	if cm := jsonx.Object(o["comments"]); cm != nil {
		for id, raw := range cm {
			var list []json.RawMessage
			if json.Unmarshal(raw, &list) != nil || list == nil {
				return Contents{}, Damaged, "comments on " + id
			}
			for _, x := range list {
				if jsonx.Object(x) == nil {
					return Contents{}, Damaged, "a comment on " + id
				}
			}
			c.Comments[id] = list
		}
	}
	return c, "", ""
}

func itoa(i int) string { b, _ := json.Marshal(i); return string(b) }

// Modes of importing a check-in.
const (
	New     = "new"     // not here yet: added
	Update  = "update"  // yours takes the file's settings and media, keeps its history
	Replace = "replace" // yours is swapped for the file's, history included
	Copy    = "copy"    // the file's is added beside yours
)

// ImportChoice is one check-in from the file, how to import it, and whether with its history.
type ImportChoice struct {
	CheckinID   string `json:"checkinId"`
	Mode        string `json:"mode"`
	WithHistory bool   `json:"withHistory"`
}

// Step is what one choice does here: the mode it gets (New when there's nothing to update),
// the id and name the check-in gets, and the check-in of yours it updates or replaces.
type Step struct {
	FileID string `json:"fileId"`
	Mode   string `json:"mode"`
	ID     string `json:"id"` // for update and replace: yours
	Name   string `json:"name"`
}

// Match is your check-in the file's c would update or replace: the same id, else the same name
// (case ignored).
func Match(local []model.Checkin, c model.Checkin) *model.Checkin {
	for i := range local {
		if local[i].ID == c.ID {
			return &local[i]
		}
	}
	for i := range local {
		if grouping.CompareFold(local[i].Name, c.Name) == 0 {
			return &local[i]
		}
	}
	return nil
}

// Plan works out, in order, what each choice does on a phone whose check-ins are local (each
// one's effect on the list counts for the next). newIDs: one fresh id per choice, used when a
// new or copied check-in can't keep the file's.
func Plan(local []model.Checkin, file []model.Checkin, choices []ImportChoice, newIDs []string) []Step {
	list := append([]model.Checkin{}, local...)
	out := []Step{}
	for i, ch := range choices {
		var src *model.Checkin
		for j := range file {
			if file[j].ID == ch.CheckinID {
				src = &file[j]
				break
			}
		}
		if src == nil {
			continue
		}
		m := Match(list, *src)
		mode := ch.Mode
		if m == nil && mode != Copy {
			mode = New
		}
		switch mode {
		case New, Copy:
			idFree := true
			names := map[string]bool{}
			for _, c := range list {
				idFree = idFree && c.ID != src.ID
				names[grouping.Lower(c.Name)] = true
			}
			id := src.ID
			if mode != New || !idFree {
				if i < len(newIDs) {
					id = newIDs[i]
				}
			}
			name := src.Name
			if names[grouping.Lower(name)] {
				name = src.Name + " (imported)"
				for n := 2; names[grouping.Lower(name)] && n <= 99; n++ {
					name = src.Name + " (imported " + itoa(n) + ")"
				}
			}
			added := *src
			added.ID, added.Name = id, name
			list = append(list, added)
			out = append(out, Step{FileID: src.ID, Mode: mode, ID: id, Name: name})
		default:
			keep := m.ID
			for j := range list {
				if list[j].ID == keep {
					n := *src
					n.ID = keep
					list[j] = n
				}
			}
			out = append(out, Step{FileID: src.ID, Mode: mode, ID: keep, Name: src.Name})
		}
	}
	return out
}

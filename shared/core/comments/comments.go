// Package comments is comments on check-ins, tasks and notes (table comment), on your devices
// ("k:" items) and with the people things are shared with ("~c:" items). It is the Go twin of
// the Kotlin core's Comments: the rules are the same, and shared/core/vectors/comments.json
// checks both. What isn't here stays in the apps: when you last looked at a thread (a setting),
// backups' format, and the item texts' formatting.
package comments

import (
	"encoding/json"
	"strings"

	"gist.dev/core/dbx"
	"gist.dev/core/effects"
	"gist.dev/core/jsonx"
	"gist.dev/core/links"
)

const (
	DevicePrefix = "k:"
	LinkPrefix   = "~c:"
	itemSenders  = "sender" // on the sender's own item
	itemYours    = "you"    // on the receiver's
	MaxLength    = 4000
	maxName      = 100
)

// Comment is one comment. Thread: a check-in's id, or "<connection id>/<their id>". Mine: you
// wrote it; Via: the connection it came through. GotAt: when it reached this device.
type Comment struct {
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

// Item is one item for sync: its key and value (a JSON object, written by the app).
type Item struct {
	Key   string          `json:"key"`
	Value json.RawMessage `json:"item"`
}

const columns = "id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at"

func query(db dbx.DB, where string, args ...dbx.Value) ([]Comment, error) {
	rows, err := db.Query("SELECT "+columns+" FROM comment WHERE "+where+" ORDER BY created_at, id", args...)
	if err != nil {
		return nil, err
	}
	out := make([]Comment, 0, len(rows))
	for _, r := range rows {
		out = append(out, read(r))
	}
	return out, nil
}

func read(r dbx.Row) Comment {
	s := func(k string) string { v, _ := r[k].(string); return v }
	n := func(k string) int64 {
		switch v := r[k].(type) {
		case int64:
			return v
		case float64:
			return int64(v)
		}
		return 0
	}
	return Comment{ID: s("id"), Thread: s("thread"), Text: s("text"), Name: s("author_name"), Mine: n("mine") != 0,
		Via: s("via"), At: n("created_at"), UpdatedAt: n("updated_at"), Deleted: n("deleted") != 0, GotAt: n("got_at")}
}

func bit(b bool) int64 {
	if b {
		return 1
	}
	return 0
}

func put(db dbx.DB, profile string, c Comment) error {
	_, err := db.Exec("INSERT OR REPLACE INTO comment (profile_id, "+columns+") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
		profile, c.ID, c.Thread, c.Text, c.Name, bit(c.Mine), c.Via, c.At, c.UpdatedAt, bit(c.Deleted), c.GotAt)
	return err
}

// All is every comment, tombstones too, oldest first.
func All(db dbx.DB, profile string) ([]Comment, error) {
	return query(db, "profile_id = ?", profile)
}

// On is thread's comments, oldest first, without the deleted ones.
func On(db dbx.DB, profile, thread string) ([]Comment, error) {
	return query(db, "profile_id = ? AND thread = ? AND deleted = 0", profile, thread)
}

// Get is comment id, or nil.
func Get(db dbx.DB, profile, id string) (*Comment, error) {
	list, err := query(db, "profile_id = ? AND id = ?", profile, id)
	if err != nil || len(list) == 0 {
		return nil, err
	}
	return &list[0], nil
}

// trim is Kotlin's trim().
func trim(s string) string { return strings.TrimFunc(s, links.IsKotlinSpace) }

// take is Kotlin's take(n): the first n UTF-16 units. A pair cut in half loses its first half
// too (Go text can't hold half of one).
func take(s string, n int) string {
	units := 0
	for i, r := range s {
		w := 1
		if r >= 0x10000 {
			w = 2
		}
		if units+w > n {
			return s[:i]
		}
		units += w
	}
	return s
}

func maxInt64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}

// Add adds your comment text on thread, with id and your name; nil when the text is blank.
func Add(db dbx.DB, profile, thread, text, id, name string, now int64) (*Comment, error) {
	t := trim(text)
	if t == "" {
		return nil, nil
	}
	c := Comment{ID: id, Thread: thread, Text: t, Name: name, Mine: true, At: now, UpdatedAt: now, GotAt: now}
	return &c, put(db, profile, c)
}

func mineAndThere(db dbx.DB, profile, id string) (*Comment, error) {
	c, err := Get(db, profile, id)
	if err != nil || c == nil || !c.Mine || c.Deleted {
		return nil, err
	}
	return c, nil
}

// Edit changes your comment id to text; false when it's not yours, gone, blank or the same.
func Edit(db dbx.DB, profile, id, text string, now int64) (bool, error) {
	c, err := mineAndThere(db, profile, id)
	if err != nil || c == nil {
		return false, err
	}
	t := trim(text)
	if t == "" || t == c.Text {
		return false, nil
	}
	c.Text, c.UpdatedAt = t, maxInt64(now, c.UpdatedAt+1)
	return true, put(db, profile, *c)
}

// Delete deletes your comment id (it stays as a blank tombstone, so the delete spreads).
func Delete(db dbx.DB, profile, id string, now int64) (bool, error) {
	c, err := mineAndThere(db, profile, id)
	if err != nil || c == nil {
		return false, err
	}
	c.Text, c.Deleted, c.UpdatedAt = "", true, maxInt64(now, c.UpdatedAt+1)
	return true, put(db, profile, *c)
}

// Restore brings a backup's comments (list, as the app's backup wrote them) onto thread: added,
// or updated where the file's is newer. Without keepIDs (a copy on another thread) entry i gets
// newIDs[i]. How many it wrote.
func Restore(db dbx.DB, profile, thread string, list json.RawMessage, keepIDs bool, newIDs []string, now int64) (int, error) {
	n := 0
	for i, item := range jsonx.Array(list) {
		o := jsonx.Object(item)
		if o == nil {
			continue
		}
		text := take(trim(jsonx.String(o["text"], "")), MaxLength)
		fileID := jsonx.String(o["id"], "")
		if text == "" || fileID == "" {
			continue
		}
		at := jsonx.Long(o["at"], now)
		id := fileID
		if !keepIDs {
			if i >= len(newIDs) {
				return n, errInvalid("restore: not enough new ids")
			}
			id = newIDs[i]
		}
		c := Comment{ID: id, Thread: thread, Text: text, Name: take(jsonx.String(o["name"], ""), maxName),
			Mine: jsonx.Bool(o["mine"], false), Via: jsonx.String(o["via"], ""), At: at,
			UpdatedAt: jsonx.Long(o["updatedAt"], at), GotAt: at}
		cur, err := Get(db, profile, c.ID)
		if err != nil {
			return n, err
		}
		if cur != nil && (cur.Thread != thread || cur.UpdatedAt >= c.UpdatedAt) {
			continue
		}
		if cur != nil {
			c.GotAt = cur.GotAt
		}
		if err := put(db, profile, c); err != nil {
			return n, err
		}
		n++
	}
	return n, nil
}

// KV is one sync item as the app read it (order matters: it's the order they're taken in).
type KV struct {
	Key  string
	Text string
}

// fromItem reads a device item (the app's Comments.toJson); false when it isn't one.
func fromItem(text string) (Comment, bool) {
	o := jsonx.Object(json.RawMessage(text))
	if o == nil {
		return Comment{}, false
	}
	var id, thread string
	if json.Unmarshal(o["id"], &id) != nil || json.Unmarshal(o["thread"], &thread) != nil {
		return Comment{}, false // getString: required, and text
	}
	at := jsonx.Long(o["at"], 0)
	return Comment{ID: id, Thread: thread, Text: jsonx.String(o["text"], ""), Name: jsonx.String(o["name"], ""),
		Mine: jsonx.Bool(o["mine"], false), Via: jsonx.String(o["via"], ""), At: at,
		UpdatedAt: jsonx.Long(o["updatedAt"], at), Deleted: jsonx.Bool(o["deleted"], false)}, true
}

// notify asks for a notification per thread of news, in the order they came.
func notify(db dbx.DB, profile string, news []Comment, now int64) error {
	var threads []string
	byThread := map[string][]string{}
	for _, c := range news {
		if _, ok := byThread[c.Thread]; !ok {
			threads = append(threads, c.Thread)
		}
		byThread[c.Thread] = append(byThread[c.Thread], c.ID)
	}
	for _, t := range threads {
		if err := effects.NotifyComments(db, profile, t, byThread[t], now); err != nil {
			return err
		}
	}
	return nil
}

// TakeDeviceItems takes in your other devices' comments: the later change of each wins. gone:
// threads of yours that were deleted (their comments went with them). The new ones written by
// someone else (a notification is asked for each thread), and whether anything changed.
func TakeDeviceItems(db dbx.DB, profile string, items []KV, gone []string, now int64) ([]Comment, bool, error) {
	isGone := map[string]bool{}
	for _, g := range gone {
		isGone[g] = true
	}
	changed := false
	news := []Comment{}
	for _, it := range items {
		if !strings.HasPrefix(it.Key, DevicePrefix) {
			continue
		}
		c, ok := fromItem(it.Text)
		if !ok || isGone[c.Thread] {
			continue
		}
		cur, err := Get(db, profile, c.ID)
		if err != nil {
			return nil, false, err
		}
		if cur != nil && cur.UpdatedAt >= c.UpdatedAt {
			continue
		}
		c.GotAt = now
		if cur != nil {
			c.GotAt = cur.GotAt
		}
		if err := put(db, profile, c); err != nil {
			return nil, false, err
		}
		changed = true
		if cur == nil && !c.Mine && !c.Deleted {
			news = append(news, c)
		}
	}
	return news, changed, notify(db, profile, news, now)
}

// LinkItems is what connection linkID gets: every comment on your things shared with it
// (shared: their ids), and yours on what it shares with you. myName signs yours.
func LinkItems(db dbx.DB, profile, linkID string, shared []string, myName string) ([]Item, error) {
	isShared := map[string]bool{}
	for _, s := range shared {
		isShared[s] = true
	}
	all, err := All(db, profile)
	if err != nil {
		return nil, err
	}
	theirs := linkID + "/"
	out := []Item{}
	for _, c := range all {
		var on, item string
		switch {
		case isShared[c.Thread]:
			on, item = c.Thread, itemSenders
		case c.Mine && strings.HasPrefix(c.Thread, theirs):
			on, item = strings.TrimPrefix(c.Thread, theirs), itemYours
		default:
			continue
		}
		name := c.Name
		if c.Mine {
			name = myName
		}
		v := linkItem{On: on, Item: item, Name: name, Text: c.Text, At: c.At, UpdatedAt: c.UpdatedAt, Deleted: c.Deleted}
		b, err := json.Marshal(v)
		if err != nil {
			return nil, err
		}
		out = append(out, Item{LinkPrefix + c.ID, b})
	}
	return out, nil
}

type linkItem struct {
	On        string `json:"on"`
	Item      string `json:"item"`
	Name      string `json:"name"`
	Text      string `json:"text"`
	At        int64  `json:"at"`
	UpdatedAt int64  `json:"updatedAt"`
	Deleted   bool   `json:"deleted,omitempty"`
}

// TakeLinkItems takes in the comments connection linkID sends: on its own things, and on yours
// shared with it (shared: their ids). Only ones that came from it can change. The new ones (a
// notification is asked for each thread), and whether anything changed.
func TakeLinkItems(db dbx.DB, profile, linkID string, got []KV, shared []string, now int64) ([]Comment, bool, error) {
	isShared := map[string]bool{}
	for _, s := range shared {
		isShared[s] = true
	}
	changed := false
	news := []Comment{}
	for _, it := range got {
		if !strings.HasPrefix(it.Key, LinkPrefix) {
			continue
		}
		id := strings.TrimPrefix(it.Key, LinkPrefix)
		o := jsonx.Object(json.RawMessage(it.Text))
		if o == nil {
			continue
		}
		on := jsonx.String(o["on"], "")
		if on == "" || id == "" {
			continue
		}
		var thread string
		switch jsonx.String(o["item"], "") {
		case itemSenders:
			thread = linkID + "/" + on
		case itemYours:
			if !isShared[on] {
				continue // only what you share with them
			}
			thread = on
		default:
			continue
		}
		cur, err := Get(db, profile, id)
		if err != nil {
			return nil, false, err
		}
		if cur != nil && (cur.Mine || cur.Via != linkID || cur.Thread != thread) {
			continue
		}
		at := jsonx.Long(o["at"], 0)
		updatedAt := jsonx.Long(o["updatedAt"], at)
		if cur != nil && cur.UpdatedAt >= updatedAt {
			continue
		}
		deleted := jsonx.Bool(o["deleted"], false)
		text := ""
		if !deleted {
			text = take(jsonx.String(o["text"], ""), MaxLength)
		}
		c := Comment{ID: id, Thread: thread, Text: text, Name: take(jsonx.String(o["name"], ""), maxName), Via: linkID,
			At: at, UpdatedAt: updatedAt, Deleted: deleted, GotAt: now}
		if cur != nil {
			c.GotAt = cur.GotAt
		}
		if err := put(db, profile, c); err != nil {
			return nil, false, err
		}
		changed = true
		if cur == nil && !deleted {
			news = append(news, c)
		}
	}
	return news, changed, notify(db, profile, news, now)
}

type invalidError string

func (e invalidError) Error() string { return string(e) }

func errInvalid(s string) error { return invalidError(s) }

// IsInvalid: the error is about the request, not the database.
func IsInvalid(err error) bool { _, ok := err.(invalidError); return ok }

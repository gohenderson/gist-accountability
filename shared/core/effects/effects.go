// Package effects writes the effects a command asks for into the pending_effect table, in the
// command's own transaction (CONTRACT.md, "Effects"). The app carries them out and deletes them.
// Each effect is idempotent per (kind, key): writing one again replaces its payload and raises
// its seq, so effects coalesce.
package effects

import (
	"encoding/json"

	"gist.dev/core/dbx"
	"gist.dev/core/jsonx"
)

// Kinds.
const (
	Notification = "notification"
)

// Put writes effect (kind, key) for profile with payload. Android 10's SQLite has no upsert, so
// it updates the row if there is one and otherwise inserts it.
func Put(db dbx.DB, profile, kind, key, payload string, now int64) error {
	_, err := db.Batch([]dbx.Stmt{
		{SQL: "UPDATE pending_effect SET seq = seq + 1, payload = ? WHERE profile_id = ? AND kind = ? AND key = ?",
			Args: []dbx.Value{payload, profile, kind, key}},
		{SQL: "INSERT OR IGNORE INTO pending_effect (profile_id, kind, key, seq, payload, created_at) VALUES (?, ?, ?, 1, ?, ?)",
			Args: []dbx.Value{profile, kind, key, payload, now}},
	})
	return err
}

// Payload is effect (kind, key)'s payload while it's pending, or "" and false.
func Payload(db dbx.DB, profile, kind, key string) (string, bool, error) {
	rows, err := db.Query("SELECT payload FROM pending_effect WHERE profile_id = ? AND kind = ? AND key = ?", profile, kind, key)
	if err != nil || len(rows) == 0 {
		return "", false, err
	}
	s, _ := rows[0]["payload"].(string)
	return s, true, nil
}

// CommentsKey is the notification effect for new comments on thread.
func CommentsKey(thread string) string { return "comments:" + thread }

type commentsPayload struct {
	V      int      `json:"v"`
	Thread string   `json:"thread"`
	IDs    []string `json:"ids"`
}

// NotifyComments asks for a notification of new comments ids on thread, adding them to any
// still waiting for it: {"v":1,"thread","ids"}.
func NotifyComments(db dbx.DB, profile, thread string, ids []string, now int64) error {
	key := CommentsKey(thread)
	cur, ok, err := Payload(db, profile, Notification, key)
	if err != nil {
		return err
	}
	var all []string
	seen := map[string]bool{}
	add := func(id string) {
		if !seen[id] {
			seen[id] = true
			all = append(all, id)
		}
	}
	if ok {
		for _, id := range jsonx.Array(jsonx.Object(json.RawMessage(cur))["ids"]) {
			if s := jsonx.String(id, ""); s != "" {
				add(s)
			}
		}
	}
	for _, id := range ids {
		add(id)
	}
	b, err := json.Marshal(commentsPayload{1, thread, all})
	if err != nil {
		return err
	}
	return Put(db, profile, Notification, key, string(b), now)
}

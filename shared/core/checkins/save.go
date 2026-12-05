package checkins

import (
	"bytes"

	"gist.dev/core/dbx"
	"gist.dev/core/model"
	"gist.dev/core/settings"
)

// Store's settings that saving check-ins reads and writes (namespace "gist").
const (
	NS          = "gist"
	KeySaved    = "checkinsSaved" // the list has been saved (before: the examples)
	KeyTracking = "trackChanges"  // keeping track of changes and deletions, for your devices
	KeyOrderAt  = "orderAt"       // when the order last changed here
)

func inBacklog(c model.Checkin) bool { return c.Task && !c.Enabled && c.DoneAt == nil }

func sameTime(a, b *int64) bool { return a == nil && b == nil || a != nil && b != nil && *a == *b }

// same: the same check-in apart from when it changed.
func same(a, b model.Checkin) bool {
	a.UpdatedAt, b.UpdatedAt = nil, nil
	x, err1 := EncodeForDB(a)
	y, err2 := EncodeForDB(b)
	return err1 == nil && err2 == nil && bytes.Equal(x, y)
}

// EncodeForDB is a check-in as it crosses to and from the database calls: its canonical stored
// form, with backlogAt kept for one that isn't a task too.
func EncodeForDB(c model.Checkin) ([]byte, error) {
	b, err := model.Encode(c)
	if err != nil || c.Task || c.BacklogAt == nil {
		return b, err
	}
	out := append([]byte{}, b[:len(b)-1]...)
	out = append(out, []byte(`,"backlogAt":`)...)
	out = append(out, []byte(itoa(*c.BacklogAt))...)
	return append(out, '}'), nil
}

func itoa(n int64) string {
	var b [24]byte
	i := len(b)
	neg := n < 0
	u := uint64(n)
	if neg {
		u = uint64(-n)
	}
	for {
		i--
		b[i] = byte('0' + u%10)
		u /= 10
		if u == 0 {
			break
		}
	}
	if neg {
		i--
		b[i] = '-'
	}
	return string(b[i:])
}

// Save saves list as the profile's check-ins (Store's checkins = list) and returns it as saved:
// a task that has just gone into the backlog gets backlogAt now (unless it came with its own
// time); with tracking on, one changed here gets updatedAt now, deleted ones are remembered (so
// your devices delete them too), and a new order is stamped. The first save marks the list
// saved. A deleted check-in's comments go too.
func Save(db dbx.DB, profile string, list []model.Checkin, now int64) ([]model.Checkin, error) {
	saved, err := settings.GetBool(db, profile, NS, KeySaved, false)
	if err != nil {
		return nil, err
	}
	tracking, err := settings.GetBool(db, profile, NS, KeyTracking, false)
	if err != nil {
		return nil, err
	}
	was := map[string]model.Checkin{}
	var wasOrder []string
	if saved {
		old, err := Read(db, profile)
		if err != nil {
			return nil, err
		}
		for _, c := range old {
			if _, ok := was[c.ID]; !ok {
				wasOrder = append(wasOrder, c.ID)
			}
			was[c.ID] = c
		}
	}
	out := []model.Checkin{}
	seen := map[string]bool{}
	given := map[string]bool{}
	for _, c := range list {
		given[c.ID] = true
		old, had := was[c.ID]
		var oldBacklog, oldUpdated *int64
		if had {
			oldBacklog, oldUpdated = old.BacklogAt, old.UpdatedAt
		}
		if inBacklog(c) && !(had && inBacklog(old)) && sameTime(c.BacklogAt, oldBacklog) {
			t := now
			c.BacklogAt = &t
		}
		if tracking && sameTime(c.UpdatedAt, oldUpdated) && (!had || !same(c, old)) {
			t := now
			c.UpdatedAt = &t
		}
		if !seen[c.ID] {
			seen[c.ID] = true
			out = append(out, c)
		}
	}
	var gone []string
	for _, id := range wasOrder {
		if !given[id] {
			gone = append(gone, id)
		}
	}
	if tracking && len(gone) > 0 {
		d, err := ReadDeleted(db, profile)
		if err != nil {
			return nil, err
		}
		var list []Deleted
		for id, at := range d {
			list = append(list, Deleted{id, at})
		}
		for _, id := range gone {
			if _, ok := d[id]; !ok {
				list = append(list, Deleted{id, now})
			}
		}
		if err := WriteDeleted(db, profile, list); err != nil {
			return nil, err
		}
	}
	reordered := false
	if tracking {
		var before, after []string
		for _, id := range wasOrder {
			if seen[id] {
				before = append(before, id)
			}
		}
		for _, c := range out {
			if _, ok := was[c.ID]; ok {
				after = append(after, c.ID)
			}
		}
		reordered = len(before) != len(after)
		for i := 0; !reordered && i < len(before); i++ {
			reordered = before[i] != after[i]
		}
	}
	if err := Write(db, profile, out, gone); err != nil {
		return nil, err
	}
	var puts []settings.Put
	if !saved {
		puts = append(puts, settings.Put{Key: KeySaved, Value: &settings.Value{Type: settings.Bool, Value: true}})
	}
	if reordered {
		puts = append(puts, settings.Put{Key: KeyOrderAt, Value: &settings.Value{Type: settings.Long, Value: now}})
	}
	return out, settings.Commit(db, profile, NS, false, puts)
}

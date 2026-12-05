// Package checkins is a profile's check-ins, tasks and notes as database rows (tables checkin,
// checkin_trigger, step, question and checkin_share), the waiting list (pending) and what was
// deleted (deleted_item): the Go twin of the Kotlin core's CheckinRows, PendingRows and
// DeletedRows. Check-ins cross as their canonical stored JSON (package model); what to stamp
// and what counts as deleted stays in the app's Store until settings move.
package checkins

import (
	"sort"

	"gist.dev/core/days"
	"gist.dev/core/dbx"
	"gist.dev/core/model"
	"gist.dev/core/plan"
	"gist.dev/core/trigger"
)

// Sounds the apps store in place of a sound's address.
const (
	Silent = "silent" // vibrate only
	Quiet  = "quiet"  // no alarm: a quiet reminder
)

func bit(b bool) int64 {
	if b {
		return 1
	}
	return 0
}

func orNil(s string) any {
	if s == "" {
		return nil
	}
	return s
}

func ptr(p *int64) any {
	if p == nil {
		return nil
	}
	return *p
}

// repeatCols is a repeat as its kind, its days as bits (bit 0: the month's last day) and its date.
func repeatCols(r plan.Repeat) (string, int64, any) {
	var bits int64
	for d := range r.Days {
		if d == plan.LastDay {
			bits |= 1
		} else if d >= 0 && d < 63 {
			bits |= 1 << uint(d)
		}
	}
	var date any
	if r.Kind == plan.Once && r.Date != (days.Date{}) {
		date = r.Date.String()
	}
	return r.Kind, bits, date
}

func repeatFrom(kind string, bits int64, date string) plan.Repeat {
	r := plan.Repeat{Kind: kind, Days: map[int]bool{}}
	for i := 0; i <= 31; i++ {
		if bits&(1<<uint(i)) != 0 {
			if i == 0 {
				r.Days[plan.LastDay] = true
			} else {
				r.Days[i] = true
			}
		}
	}
	if date != "" {
		if d, err := days.Parse(date); err == nil {
			r.Date = d
		}
	}
	return r
}

type stmts []dbx.Stmt

func (s *stmts) add(sql string, args ...dbx.Value) { *s = append(*s, dbx.Stmt{SQL: sql, Args: args}) }

const checkinCols = "profile_id, id, position, kind, name, description, category, enabled, about_yesterday, commitment, alert, " +
	"sound_uri, sound_title, snooze_minutes, voice_source, voice_text, voice_headphones_only, repeat_kind, repeat_days, repeat_date, " +
	"background_kind, background_interval_sec, background_caption, time_commitment, follows_up_id, assignee, done_at, done_by, " +
	"backlog_at, linked_from, linked_assignee, linked_gone, linked_done_at, updated_at, is_note, note_id"

const triggerCols = "profile_id, checkin_id, position, kind, hour, minute, repeat_kind, repeat_days, repeat_date, where_mode, " +
	"place_name, place_lat, place_lon, place_radius_m, window_start_min, window_end_min, once_per_day, min_run_minutes"

func marks(n int) string {
	s := "?"
	for i := 1; i < n; i++ {
		s += ", ?"
	}
	return s
}

func place(p *trigger.Place) (any, any, any, any) {
	if p == nil {
		return nil, nil, nil, nil
	}
	return p.Name, p.Lat, p.Lon, int64(p.RadiusM)
}

func minutes(c *trigger.Clock) any {
	if c == nil {
		return nil
	}
	return int64(c.Hour*60 + c.Minute)
}

// Write replaces profile's check-ins with list, in its order; gone: deleted ones, whose
// comments go too.
func Write(db dbx.DB, profile string, list []model.Checkin, gone []string) error {
	var s stmts
	// Their triggers, steps, questions and shares go too (by foreign key; said here as well,
	// for a database without them on).
	for _, t := range []string{"question", "step", "checkin_trigger", "checkin_share", "checkin"} {
		s.add("DELETE FROM "+t+" WHERE profile_id = ?", profile)
	}
	for i, c := range list {
		alert, sound := "sound", orNil(c.SoundURI)
		switch c.SoundURI {
		case Silent:
			alert, sound = "vibrate", nil
		case Quiet:
			alert, sound = "quiet", nil
		}
		kind := "checkin"
		if c.Task {
			kind = "task"
		}
		rk, rd, rdate := repeatCols(c.Repeat)
		s.add("INSERT INTO checkin ("+checkinCols+") VALUES ("+marks(36)+")",
			profile, c.ID, int64(i), kind, c.Name, c.Description, c.Category, bit(c.Enabled), bit(c.AboutYesterday), c.Commitment, alert,
			sound, c.SoundTitle, int64(c.SnoozeMinutes), c.VoiceSource, c.VoiceText, bit(c.VoiceHeadphonesOnly), rk, rd, rdate,
			c.Background.Kind, int64(c.Background.IntervalSec), c.Background.Caption, c.TimeCommitment, orNil(c.FollowsUp), c.Assignee,
			ptr(c.DoneAt), orNil(c.DoneBy), ptr(c.BacklogAt), orNil(c.LinkedFrom), c.LinkedAssignee, bit(c.LinkedGone), ptr(c.LinkedDoneAt),
			ptr(c.UpdatedAt), bit(c.Note), orNil(c.SeeNote))
		pos := int64(0)
		for _, t := range c.Times {
			var tk, td, tdate any
			if t.Days != nil {
				k, d, dt := repeatCols(*t.Days)
				tk, td, tdate = k, d, dt
			}
			pn, plat, plon, pr := place(t.Place)
			s.add("INSERT INTO checkin_trigger ("+triggerCols+") VALUES ("+marks(18)+")",
				profile, c.ID, pos, trigger.Time, int64(t.Hour), int64(t.Minute), tk, td, tdate, t.Where, pn, plat, plon, pr, nil, nil, int64(1), int64(0))
			pos++
		}
		for _, e := range c.Events {
			k, d, dt := repeatCols(e.Days)
			pn, plat, plon, pr := place(e.Place)
			s.add("INSERT INTO checkin_trigger ("+triggerCols+") VALUES ("+marks(18)+")",
				profile, c.ID, pos, e.Kind, nil, nil, k, d, dt, e.Where, pn, plat, plon, pr, minutes(e.WindowStart), minutes(e.WindowEnd),
				bit(e.OncePerDay), int64(e.MinRunMinutes))
			pos++
		}
		for si, st := range c.Steps {
			s.add("INSERT INTO step (profile_id, checkin_id, position, id, kind, math_count, math_level, scan_code, scan_label, pick_count) VALUES ("+marks(10)+")",
				profile, c.ID, int64(si), st.ID, st.Kind, int64(st.MathCount), int64(st.MathLevel), orNil(st.ScanCode), st.ScanLabel, int64(st.PickCount))
			for qi, q := range st.Questions {
				s.add("INSERT INTO question (profile_id, checkin_id, step_position, position, id, text, type, yes_is_good) VALUES ("+marks(8)+")",
					profile, c.ID, int64(si), int64(qi), q.ID, q.Text, q.Type, bit(q.YesIsGood))
			}
		}
		shared := append([]string{}, c.SharedWith...)
		sort.Strings(shared)
		for _, l := range shared {
			s.add("INSERT INTO checkin_share (profile_id, checkin_id, connection_id) VALUES (?, ?, ?)", profile, c.ID, l)
		}
	}
	for _, g := range gone {
		s.add("DELETE FROM comment WHERE profile_id = ? AND thread = ?", profile, g)
	}
	_, err := db.Batch(s)
	return err
}

func str(r dbx.Row, k string) string { v, _ := r[k].(string); return v }

func num(r dbx.Row, k string) (int64, bool) {
	switch n := r[k].(type) {
	case int64:
		return n, true
	case float64:
		return int64(n), true
	}
	return 0, false
}

func n(r dbx.Row, k string) int64 { v, _ := num(r, k); return v }

func optN(r dbx.Row, k string) *int64 {
	if v, ok := num(r, k); ok {
		return &v
	}
	return nil
}

func real(r dbx.Row, k string) float64 {
	switch v := r[k].(type) {
	case float64:
		return v
	case int64:
		return float64(v)
	}
	return 0
}

// Read is profile's check-ins, in order.
func Read(db dbx.DB, profile string) ([]model.Checkin, error) {
	shares := map[string][]string{}
	rows, err := db.Query("SELECT checkin_id, connection_id FROM checkin_share WHERE profile_id = ?", profile)
	if err != nil {
		return nil, err
	}
	for _, r := range rows {
		shares[str(r, "checkin_id")] = append(shares[str(r, "checkin_id")], str(r, "connection_id"))
	}
	type sk struct {
		id  string
		pos int64
	}
	questions := map[sk][]model.Question{}
	if rows, err = db.Query("SELECT * FROM question WHERE profile_id = ? ORDER BY checkin_id, step_position, position", profile); err != nil {
		return nil, err
	}
	for _, r := range rows {
		k := sk{str(r, "checkin_id"), n(r, "step_position")}
		questions[k] = append(questions[k], model.Question{ID: str(r, "id"), Text: str(r, "text"), YesIsGood: n(r, "yes_is_good") != 0, Type: str(r, "type")})
	}
	steps := map[string][]model.Step{}
	if rows, err = db.Query("SELECT * FROM step WHERE profile_id = ? ORDER BY checkin_id, position", profile); err != nil {
		return nil, err
	}
	for _, r := range rows {
		id := str(r, "checkin_id")
		steps[id] = append(steps[id], model.Step{ID: str(r, "id"), Kind: str(r, "kind"), MathCount: int(n(r, "math_count")),
			MathLevel: int(n(r, "math_level")), ScanCode: str(r, "scan_code"), ScanLabel: str(r, "scan_label"),
			Questions: questions[sk{id, n(r, "position")}], PickCount: int(n(r, "pick_count"))})
	}
	times := map[string][]model.Time{}
	events := map[string][]trigger.Trigger{}
	if rows, err = db.Query("SELECT * FROM checkin_trigger WHERE profile_id = ? ORDER BY checkin_id, position", profile); err != nil {
		return nil, err
	}
	for _, r := range rows {
		id := str(r, "checkin_id")
		var pl *trigger.Place
		if radius, ok := num(r, "place_radius_m"); ok {
			name := "Place"
			if s, ok := r["place_name"].(string); ok {
				name = s
			}
			pl = &trigger.Place{Name: name, Lat: real(r, "place_lat"), Lon: real(r, "place_lon"), RadiusM: int(radius)}
		}
		var rep *plan.Repeat
		if k, ok := r["repeat_kind"].(string); ok {
			x := repeatFrom(k, n(r, "repeat_days"), str(r, "repeat_date"))
			rep = &x
		}
		if kind := str(r, "kind"); kind == trigger.Time {
			times[id] = append(times[id], model.Time{Hour: int(n(r, "hour")), Minute: int(n(r, "minute")), Days: rep, Where: str(r, "where_mode"), Place: pl})
		} else {
			clock := func(k string) *trigger.Clock {
				if m, ok := num(r, k); ok {
					return &trigger.Clock{Hour: int(m / 60), Minute: int(m % 60)}
				}
				return nil
			}
			days := plan.EveryDay
			if rep != nil {
				days = *rep
			}
			events[id] = append(events[id], trigger.Trigger{Kind: kind, Place: pl, Where: str(r, "where_mode"), WindowStart: clock("window_start_min"),
				WindowEnd: clock("window_end_min"), OncePerDay: n(r, "once_per_day") != 0, MinRunMinutes: int(n(r, "min_run_minutes")), Days: days})
		}
	}
	if rows, err = db.Query("SELECT * FROM checkin WHERE profile_id = ? ORDER BY position", profile); err != nil {
		return nil, err
	}
	out := make([]model.Checkin, 0, len(rows))
	for _, r := range rows {
		id := str(r, "id")
		sound := str(r, "sound_uri")
		switch str(r, "alert") {
		case "vibrate":
			sound = Silent
		case "quiet":
			sound = Quiet
		}
		out = append(out, model.Checkin{
			ID: id, Name: str(r, "name"), Times: times[id], Repeat: repeatFrom(str(r, "repeat_kind"), n(r, "repeat_days"), str(r, "repeat_date")),
			Enabled: n(r, "enabled") != 0, AboutYesterday: n(r, "about_yesterday") != 0, Steps: steps[id], SoundURI: sound,
			SoundTitle: str(r, "sound_title"),
			Background: model.Background{Kind: str(r, "background_kind"), IntervalSec: int(n(r, "background_interval_sec")), Caption: str(r, "background_caption")},
			Events:     events[id], Category: str(r, "category"), Commitment: str(r, "commitment"), SnoozeMinutes: int(n(r, "snooze_minutes")),
			VoiceSource: str(r, "voice_source"), VoiceText: str(r, "voice_text"), VoiceHeadphonesOnly: n(r, "voice_headphones_only") != 0,
			Task: str(r, "kind") == "task", DoneAt: optN(r, "done_at"), BacklogAt: optN(r, "backlog_at"), Description: str(r, "description"),
			TimeCommitment: str(r, "time_commitment"), FollowsUp: str(r, "follows_up_id"), SharedWith: shares[id], Assignee: str(r, "assignee"),
			DoneBy: str(r, "done_by"), LinkedFrom: str(r, "linked_from"), LinkedAssignee: str(r, "linked_assignee"),
			LinkedGone: n(r, "linked_gone") != 0, LinkedDoneAt: optN(r, "linked_done_at"), UpdatedAt: optN(r, "updated_at"),
			Note: n(r, "is_note") != 0, SeeNote: str(r, "note_id"),
		})
	}
	return out, nil
}

// Pending is one time waiting to be answered.
type Pending struct {
	CheckinID string `json:"checkinId"`
	Day       string `json:"day"`
	Time      string `json:"time"`
	Practice  bool   `json:"practice"`
}

// WritePending replaces profile's waiting list with list, in its order (each once).
func WritePending(db dbx.DB, profile string, list []Pending) error {
	var s stmts
	s.add("DELETE FROM pending WHERE profile_id = ?", profile)
	seen := map[Pending]bool{}
	i := int64(0)
	for _, p := range list {
		if seen[p] {
			continue
		}
		seen[p] = true
		s.add("INSERT INTO pending (profile_id, seq, checkin_id, day, time, practice) VALUES (?, ?, ?, ?, ?, ?)", profile, i, p.CheckinID, p.Day, p.Time, bit(p.Practice))
		i++
	}
	_, err := db.Batch(s)
	return err
}

// ReadPending is profile's waiting list, in order.
func ReadPending(db dbx.DB, profile string) ([]Pending, error) {
	rows, err := db.Query("SELECT * FROM pending WHERE profile_id = ? ORDER BY seq", profile)
	if err != nil {
		return nil, err
	}
	out := []Pending{}
	for _, r := range rows {
		out = append(out, Pending{str(r, "checkin_id"), str(r, "day"), str(r, "time"), n(r, "practice") != 0})
	}
	return out, nil
}

// Deleted is one deleted check-in and when.
type Deleted struct {
	ID string
	At int64
}

// WriteDeleted replaces profile's deleted check-ins.
func WriteDeleted(db dbx.DB, profile string, list []Deleted) error {
	var s stmts
	s.add("DELETE FROM deleted_item WHERE profile_id = ?", profile)
	for _, d := range list {
		s.add("INSERT OR REPLACE INTO deleted_item (profile_id, item_id, deleted_at) VALUES (?, ?, ?)", profile, d.ID, d.At)
	}
	_, err := db.Batch(s)
	return err
}

// ReadDeleted is profile's deleted check-ins: id → when.
func ReadDeleted(db dbx.DB, profile string) (map[string]int64, error) {
	rows, err := db.Query("SELECT item_id, deleted_at FROM deleted_item WHERE profile_id = ?", profile)
	if err != nil {
		return nil, err
	}
	out := map[string]int64{}
	for _, r := range rows {
		out[str(r, "item_id")] = n(r, "deleted_at")
	}
	return out, nil
}

// Package model is a check-in as the apps store it (android/core Store.parseCheckin and
// checkinJson, Steps.kt, Background.kt): reading any stored form (older ones included) into a
// Checkin, and writing it back in the one canonical form. The same JSON is what goes in the
// database, in sync files and in backups (as YAML, which the apps convert at their edge).
package model

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strings"

	"gist.dev/core/jsonx"
	"gist.dev/core/links"
	"gist.dev/core/plan"
	"gist.dev/core/trigger"
)

// Step kinds.
const (
	Math      = "math"
	Scan      = "scan"
	Questions = "questions"
	PickTasks = "pickTasks"
)

var stepKinds = map[string]bool{Math: true, Scan: true, Questions: true, PickTasks: true}

// Limits.
const (
	MaxPick     = 20
	MathLevels  = 4
	MaxProblems = 100
)

// Commitments, voice sources and backgrounds.
const (
	Strict    = "strict"
	Soft      = "soft"
	Voice     = "voice"
	VoiceText = "text"
	VoiceClip = "clip"

	BackgroundNone  = "none"
	DefaultInterval = 10
	DefaultSnooze   = 10
)

var (
	commitments     = map[string]bool{Strict: true, Soft: true, Voice: true}
	snoozeChoices   = map[int]bool{5: true, 10: true, 15: true, 20: true, 30: true}
	timeCommitments = map[string]bool{"minutes": true, "hour": true, "hours": true, "day": true, "days": true,
		"week": true, "weeks": true, "month": true, "months": true}
	backgroundKinds = map[string]bool{"none": true, "photo": true, "slideshow": true, "video": true}
	questionTypes   = map[string]bool{"yesNo": true, "number": true, "text": true}
)

// Time is a time of day a check-in rings, with its own days (nil: the check-in's repeat) and an
// optional place condition.
type Time struct {
	Hour, Minute int
	Days         *plan.Repeat
	Where        string
	Place        *trigger.Place
}

// UsesLocation: ringing depends on where you are.
func (t Time) UsesLocation() bool { return t.Where != trigger.Anywhere && t.Place != nil }

// Question is a question a questions step asks.
type Question struct {
	ID, Text  string
	YesIsGood bool
	Type      string
}

// Step is one step that runs when a check-in rings.
type Step struct {
	ID, Kind  string
	MathCount int
	MathLevel int
	ScanCode  string // "" for none
	ScanLabel string
	Questions []Question
	PickCount int
}

// Background is what's shown behind the ringing screen.
type Background struct {
	Kind        string
	IntervalSec int
	Caption     string
}

// Checkin is a check-in, task or note, with every field the apps keep.
type Checkin struct {
	ID, Name            string
	Times               []Time
	Repeat              plan.Repeat
	Enabled             bool
	AboutYesterday      bool
	Steps               []Step
	SoundURI            string // "" for the phone's default
	SoundTitle          string
	Background          Background
	Events              []trigger.Trigger
	Category            string
	Commitment          string
	VoiceSource         string
	VoiceText           string
	VoiceHeadphonesOnly bool
	SnoozeMinutes       int
	Description         string
	TimeCommitment      string
	FollowsUp           string // "" for none
	SharedWith          []string
	Assignee            string
	DoneBy              string // "" for none
	LinkedFrom          string // "" for none
	LinkedAssignee      string
	LinkedGone          bool
	LinkedDoneAt        *int64
	UpdatedAt           *int64
	Task, Note          bool
	SeeNote             string // "" for none
	DoneAt, BacklogAt   *int64
}

// Parse reads a stored check-in. newID makes ids for steps and questions saved without one.
func Parse(raw []byte, newID func() string) (Checkin, error) {
	o := jsonx.Object(raw)
	if o == nil {
		return Checkin{}, errors.New("not a check-in")
	}
	if jsonx.IsNull(o["id"]) {
		return Checkin{}, errors.New("a check-in without an id")
	}
	c := Checkin{
		ID:                  jsonx.String(o["id"], ""),
		Name:                jsonx.String(o["name"], "Check-in"),
		Times:               parseTimes(o["times"]),
		Repeat:              plan.ParseRepeat(objectOrNil(o["repeat"])),
		Enabled:             jsonx.Bool(o["enabled"], true),
		AboutYesterday:      jsonx.Bool(o["aboutYesterday"], false),
		SoundURI:            jsonx.String(o["soundUri"], ""),
		SoundTitle:          jsonx.String(o["soundTitle"], ""),
		Background:          parseBackground(o["background"]),
		Category:            strings.TrimFunc(jsonx.String(o["category"], ""), links.IsKotlinSpace),
		VoiceText:           jsonx.String(o["voiceText"], ""),
		VoiceHeadphonesOnly: jsonx.Bool(o["voiceHeadphonesOnly"], true),
		Description:         jsonx.String(o["description"], ""),
		FollowsUp:           jsonx.String(o["followsUp"], ""),
		Assignee:            jsonx.String(o["assignee"], ""),
		DoneBy:              jsonx.String(o["doneBy"], ""),
		LinkedFrom:          jsonx.String(o["linkedFrom"], ""),
		LinkedAssignee:      jsonx.String(o["linkedAssignee"], ""),
		LinkedGone:          jsonx.Bool(o["linkedGone"], false),
		LinkedDoneAt:        optLong(o, "linkedDoneAt"),
		UpdatedAt:           optLong(o, "updatedAt"),
		Note:                jsonx.Bool(o["note"], false),
		SeeNote:             jsonx.String(o["seeNote"], ""),
		DoneAt:              optLong(o, "doneAt"),
		BacklogAt:           optLong(o, "backlogAt"),
	}
	c.Task = jsonx.Bool(o["task"], false) && !c.Note
	steps, err := parseSteps(o, newID)
	if err != nil {
		return Checkin{}, err
	}
	c.Steps = steps
	for _, e := range jsonx.Array(o["events"]) {
		if jsonx.Object(e) == nil {
			continue
		}
		if t := trigger.Parse(e); t.IsPlace() || isMovement(t) {
			c.Events = append(c.Events, t)
		}
	}
	c.Commitment = jsonx.String(o["commitment"], "")
	if !commitments[c.Commitment] {
		c.Commitment = Strict
		if jsonx.Bool(o["soft"], false) {
			c.Commitment = Soft
		}
	}
	c.VoiceSource = VoiceText
	if jsonx.String(o["voiceSource"], "") == VoiceClip {
		c.VoiceSource = VoiceClip
	}
	c.SnoozeMinutes = jsonx.Int(o["snoozeMinutes"], DefaultSnooze)
	if !snoozeChoices[c.SnoozeMinutes] {
		c.SnoozeMinutes = DefaultSnooze
	}
	c.TimeCommitment = jsonx.String(o["timeCommitment"], "")
	if !timeCommitments[c.TimeCommitment] {
		c.TimeCommitment = ""
	}
	if a := o["sharedWith"]; jsonx.Array(a) != nil {
		seen := map[string]bool{}
		for _, s := range jsonx.Array(a) {
			v := jsonx.String(s, "null")
			if !seen[v] {
				seen[v] = true
				c.SharedWith = append(c.SharedWith, v)
			}
		}
	}

	// The first tasks were a check-in repeating "once" on a date: now a flag, with the date on
	// each of its times ("On a specific date").
	if c.Repeat.Kind == plan.Once {
		once := c.Repeat
		c.Task = true
		c.Repeat = plan.EveryDay
		for i := range c.Times {
			d := once
			c.Times[i].Days = &d
		}
	}
	// Saved before a check-in could have several kinds of trigger: one "trigger" for the whole
	// check-in. An event replaced the times; a place condition applied to all.
	if _, hasEvents := o["events"]; !hasEvents && jsonx.Object(o["trigger"]) != nil {
		t := trigger.Parse(o["trigger"])
		switch {
		case t.IsPlace() || isMovement(t):
			t.Days = c.Repeat
			c.Times, c.Events = nil, []trigger.Trigger{t}
		case t.Where != trigger.Anywhere && t.Place != nil:
			for i := range c.Times {
				p := *t.Place
				c.Times[i].Where, c.Times[i].Place = t.Where, &p
			}
		}
	}
	return c, nil
}

func isMovement(t trigger.Trigger) bool {
	return t.Kind == trigger.RunStart || t.Kind == trigger.RunEnd || t.Kind == trigger.RunFor
}

// objectOrNil is m when it's an object, so a non-object reads as missing.
func objectOrNil(m json.RawMessage) []byte {
	if jsonx.Object(m) == nil {
		return nil
	}
	return m
}

// optLong: present (even null, as org.json's has() says) is a number, 0 when unreadable.
func optLong(o map[string]json.RawMessage, k string) *int64 {
	m, ok := o[k]
	if !ok {
		return nil
	}
	v := jsonx.Long(m, 0)
	return &v
}

func parseTimes(m json.RawMessage) []Time {
	var out []Time
	for _, item := range jsonx.Array(m) {
		var t *Time
		if f := jsonx.Object(item); f != nil {
			if c := trigger.ParseClock(jsonx.String(f["t"], "")); c != nil {
				x := Time{Hour: c.Hour, Minute: c.Minute, Where: trigger.Anywhere}
				if jsonx.Object(f["days"]) != nil {
					r := plan.ParseRepeat(f["days"])
					x.Days = &r
				}
				if w := jsonx.String(f["where"], trigger.Anywhere); w == trigger.At || w == trigger.Away {
					x.Where = w
				}
				if p, ok := trigger.ParsePlace(objectOrNil(f["place"])); ok {
					x.Place = &p
				}
				t = &x
			}
		} else if c := trigger.ParseClock(jsonx.String(item, "")); c != nil {
			t = &Time{Hour: c.Hour, Minute: c.Minute, Where: trigger.Anywhere}
		}
		if t == nil {
			continue
		}
		dup := false
		for _, o := range out {
			if sameTime(o, *t) {
				dup = true
				break
			}
		}
		if !dup {
			out = append(out, *t)
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Hour*60+out[i].Minute < out[j].Hour*60+out[j].Minute })
	return out
}

func sameTime(a, b Time) bool {
	if a.Hour != b.Hour || a.Minute != b.Minute || a.Where != b.Where || (a.Days == nil) != (b.Days == nil) || (a.Place == nil) != (b.Place == nil) {
		return false
	}
	if a.Days != nil && !sameRepeat(*a.Days, *b.Days) {
		return false
	}
	return a.Place == nil || *a.Place == *b.Place
}

func sameRepeat(a, b plan.Repeat) bool {
	if a.Kind != b.Kind || a.Date != b.Date || len(a.Days) != len(b.Days) {
		return false
	}
	for d := range a.Days {
		if !b.Days[d] {
			return false
		}
	}
	return true
}

func parseBackground(m json.RawMessage) Background {
	b := Background{Kind: BackgroundNone, IntervalSec: DefaultInterval}
	f := jsonx.Object(m)
	if f == nil {
		return b
	}
	if k := jsonx.String(f["kind"], BackgroundNone); backgroundKinds[k] {
		b.Kind = k
	}
	b.IntervalSec = min(max(jsonx.Int(f["intervalSec"], DefaultInterval), 1), 3600)
	b.Caption = jsonx.String(f["caption"], "")
	return b
}

func parseQuestion(f map[string]json.RawMessage, id string) Question {
	q := Question{ID: id, Text: jsonx.String(f["text"], ""), YesIsGood: jsonx.Bool(f["yesIsGood"], false), Type: "yesNo"}
	if t := jsonx.String(f["type"], "yesNo"); questionTypes[t] {
		q.Type = t
	}
	return q
}

func orNew(id string, newID func() string) string {
	if id == "" {
		return newID()
	}
	return id
}

func parseStep(f map[string]json.RawMessage, newID func() string) (Step, bool) {
	kind := jsonx.String(f["kind"], "")
	if !stepKinds[kind] {
		return Step{}, false
	}
	s := Step{
		ID:        orNew(jsonx.String(f["id"], ""), newID),
		Kind:      kind,
		MathCount: min(max(jsonx.Int(f["mathCount"], 3), 0), MaxProblems),
		MathLevel: min(max(jsonx.Int(f["mathLevel"], 2), 1), MathLevels),
		ScanCode:  jsonx.String(f["scanCode"], ""),
		ScanLabel: jsonx.String(f["scanLabel"], ""),
		PickCount: min(max(jsonx.Int(f["pickCount"], 3), 1), MaxPick),
	}
	for _, q := range jsonx.Array(f["questions"]) {
		qf := jsonx.Object(q)
		if qf == nil {
			continue
		}
		if strings.TrimFunc(jsonx.String(qf["text"], ""), links.IsKotlinSpace) == "" {
			continue
		}
		s.Questions = append(s.Questions, parseQuestion(qf, orNew(jsonx.String(qf["id"], ""), newID)))
	}
	return s, true
}

// parseSteps is the step list. Check-ins saved before steps could repeat kept one math, scan and
// questions setup on the check-in plus an order of kinds; those become steps.
func parseSteps(o map[string]json.RawMessage, newID func() string) ([]Step, error) {
	arr := jsonx.Array(o["steps"])
	var objects []map[string]json.RawMessage
	for _, a := range arr {
		if f := jsonx.Object(a); f != nil {
			objects = append(objects, f)
		}
	}
	_, hasMath := o["mathCount"]
	_, hasQuestions := o["questions"]
	_, hasScan := o["scanCode"]
	if len(objects) > 0 || (len(arr) == 0 && !hasMath && !hasQuestions && !hasScan) {
		var out []Step
		for _, f := range objects {
			if s, ok := parseStep(f, newID); ok {
				out = append(out, s)
			}
		}
		return out, nil
	}
	var questions []Question
	for _, q := range jsonx.Array(o["questions"]) {
		qf := jsonx.Object(q)
		if qf == nil || jsonx.IsNull(qf["id"]) {
			return nil, errors.New("an old question without an id")
		}
		questions = append(questions, parseQuestion(qf, jsonx.String(qf["id"], "")))
	}
	mathCount := jsonx.Int(o["mathCount"], 0)
	scanCode := jsonx.String(o["scanCode"], "")
	var kinds []string
	seen := map[string]bool{}
	add := func(k string) {
		if !seen[k] {
			seen[k] = true
			kinds = append(kinds, k)
		}
	}
	for _, a := range arr {
		if k := jsonx.String(a, ""); stepKinds[k] {
			add(k)
		}
	}
	if mathCount > 0 {
		add(Math)
	}
	if scanCode != "" {
		add(Scan)
	}
	if len(questions) > 0 {
		add(Questions)
	}
	var out []Step
	for _, k := range kinds {
		switch k {
		case Math:
			out = append(out, Step{ID: newID(), Kind: k, MathCount: max(mathCount, 1), MathLevel: min(max(jsonx.Int(o["mathLevel"], 3), 1), MathLevels), PickCount: 3})
		case Scan:
			out = append(out, Step{ID: newID(), Kind: k, MathCount: 3, MathLevel: 2, ScanCode: scanCode, ScanLabel: jsonx.String(o["scanLabel"], ""), PickCount: 3})
		default:
			out = append(out, Step{ID: newID(), Kind: k, MathCount: 3, MathLevel: 2, Questions: questions, PickCount: 3})
		}
	}
	return out, nil
}

// --- writing --------------------------------------------------------------------------------

// object is a JSON object that keeps its keys in the order they're added.
type object []field

type field struct {
	k string
	v any
}

func (o object) MarshalJSON() ([]byte, error) {
	var b bytes.Buffer
	b.WriteByte('{')
	for i, f := range o {
		if i > 0 {
			b.WriteByte(',')
		}
		k, _ := marshal(f.k)
		v, err := marshal(f.v)
		if err != nil {
			return nil, err
		}
		b.Write(k)
		b.WriteByte(':')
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

func repeatJSON(r plan.Repeat) object {
	ds := []int{}
	for d := range r.Days {
		ds = append(ds, d)
	}
	sort.Ints(ds)
	o := object{{"kind", r.Kind}, {"days", ds}}
	if r.Kind == plan.Once {
		o = append(o, field{"date", r.Date.String()})
	}
	return o
}

func placeJSON(p trigger.Place) object {
	return object{{"name", p.Name}, {"lat", p.Lat}, {"lon", p.Lon}, {"radiusM", p.RadiusM}}
}

func clock(h, m int) string { return fmt.Sprintf("%02d:%02d", h, m) }

func triggerJSON(t trigger.Trigger) object {
	o := object{{"kind", t.Kind}, {"where", t.Where}, {"oncePerDay", t.OncePerDay}, {"minRunMinutes", t.MinRunMinutes}, {"days", repeatJSON(t.Days)}}
	if t.Place != nil {
		o = append(o, field{"place", placeJSON(*t.Place)})
	}
	if t.WindowStart != nil {
		o = append(o, field{"windowStart", clock(t.WindowStart.Hour, t.WindowStart.Minute)})
	}
	if t.WindowEnd != nil {
		o = append(o, field{"windowEnd", clock(t.WindowEnd.Hour, t.WindowEnd.Minute)})
	}
	return o
}

func questionJSON(q Question) object {
	o := object{{"id", q.ID}, {"text", q.Text}, {"yesIsGood", q.YesIsGood}}
	if q.Type != "yesNo" {
		o = append(o, field{"type", q.Type})
	}
	return o
}

func stepJSON(s Step) object {
	o := object{{"id", s.ID}, {"kind", s.Kind}}
	switch s.Kind {
	case Math:
		o = append(o, field{"mathCount", s.MathCount}, field{"mathLevel", s.MathLevel})
	case Scan:
		o = append(o, field{"scanCode", s.ScanCode}, field{"scanLabel", s.ScanLabel})
	case Questions:
		qs := []object{}
		for _, q := range s.Questions {
			qs = append(qs, questionJSON(q))
		}
		o = append(o, field{"questions", qs})
	case PickTasks:
		o = append(o, field{"pickCount", s.PickCount})
	}
	return o
}

// Encode is the check-in in its canonical stored form (the Kotlin core's checkinJson).
func Encode(c Checkin) ([]byte, error) {
	times := []any{}
	for _, t := range c.Times {
		if t.Days == nil && !t.UsesLocation() {
			times = append(times, clock(t.Hour, t.Minute))
			continue
		}
		o := object{{"t", clock(t.Hour, t.Minute)}}
		if t.Days != nil {
			o = append(o, field{"days", repeatJSON(*t.Days)})
		}
		if t.UsesLocation() {
			o = append(o, field{"where", t.Where}, field{"place", placeJSON(*t.Place)})
		}
		times = append(times, o)
	}
	steps := []object{}
	for _, s := range c.Steps {
		steps = append(steps, stepJSON(s))
	}
	events := []object{}
	for _, e := range c.Events {
		events = append(events, triggerJSON(e))
	}
	o := object{
		{"id", c.ID}, {"name", c.Name}, {"times", times}, {"repeat", repeatJSON(c.Repeat)},
		{"enabled", c.Enabled}, {"aboutYesterday", c.AboutYesterday}, {"soundUri", c.SoundURI},
		{"soundTitle", c.SoundTitle},
		{"background", object{{"kind", c.Background.Kind}, {"intervalSec", c.Background.IntervalSec}, {"caption", c.Background.Caption}}},
		{"steps", steps}, {"events", events}, {"category", c.Category}, {"commitment", c.Commitment},
		{"voiceSource", c.VoiceSource}, {"voiceText", c.VoiceText}, {"voiceHeadphonesOnly", c.VoiceHeadphonesOnly},
		{"snoozeMinutes", c.SnoozeMinutes},
	}
	add := func(k string, v any) { o = append(o, field{k, v}) }
	// Only when set; apps that don't know them just skip them.
	if c.Description != "" {
		add("description", c.Description)
	}
	if c.TimeCommitment != "" {
		add("timeCommitment", c.TimeCommitment)
	}
	if c.FollowsUp != "" {
		add("followsUp", c.FollowsUp)
	}
	if len(c.SharedWith) > 0 {
		s := append([]string{}, c.SharedWith...)
		sort.Strings(s)
		add("sharedWith", s)
	}
	if c.Assignee != "" {
		add("assignee", c.Assignee)
	}
	if c.DoneBy != "" {
		add("doneBy", c.DoneBy)
	}
	if c.LinkedFrom != "" {
		add("linkedFrom", c.LinkedFrom)
	}
	if c.LinkedAssignee != "" {
		add("linkedAssignee", c.LinkedAssignee)
	}
	if c.LinkedGone {
		add("linkedGone", true)
	}
	if c.LinkedDoneAt != nil {
		add("linkedDoneAt", *c.LinkedDoneAt)
	}
	if c.UpdatedAt != nil {
		add("updatedAt", *c.UpdatedAt)
	}
	if c.Task {
		add("task", true)
	}
	if c.DoneAt != nil {
		add("doneAt", *c.DoneAt)
	}
	if c.Task && c.BacklogAt != nil {
		add("backlogAt", *c.BacklogAt)
	}
	if c.Note {
		add("note", true)
	}
	if c.SeeNote != "" {
		add("seeNote", c.SeeNote)
	}
	return marshal(o)
}

// Normalize reads a stored check-in and writes it back canonically.
func Normalize(raw []byte, newID func() string) ([]byte, error) {
	c, err := Parse(raw, newID)
	if err != nil {
		return nil, err
	}
	return Encode(c)
}

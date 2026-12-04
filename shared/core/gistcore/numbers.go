package gistcore

import (
	"encoding/json"
	"errors"
	"strconv"

	"gist.dev/core/grouping"
	"gist.dev/core/mathgen"
	"gist.dev/core/rundetect"
	"gist.dev/core/stats"
)

// Maths problems (mathgen), stats and scores (stats), start-page grouping (grouping) and run
// detection (rundetect).

func parse(s string, v any, what string) error {
	if err := json.Unmarshal([]byte(s), v); err != nil {
		return errors.New("invalid: not " + what)
	}
	return nil
}

// MathProblem is the problem at level from seed, as JSON {"text", "answer"}.
func MathProblem(level int, seed int64) (problem string, err error) {
	defer guard(&err)
	return toJSON(mathgen.Make(level, seed))
}

// RngNext is the first count outputs of Gist's generator from seed, as a JSON list (signed
// 64-bit numbers as text, so none lose digits).
func RngNext(seed int64, count int) (list string, err error) {
	defer guard(&err)
	r := mathgen.New(seed)
	out := []string{}
	for i := 0; i < count; i++ {
		out = append(out, strconv.FormatInt(int64(r.Next()), 10))
	}
	return toJSON(out)
}

// A day's results cross as JSON {time: {"status", "answers": {id: bool}, "values": {id: text},
// "took": {"start" (or null), "steps"} or null}}; results as {day: that}; questions as
// [{"id", "yesIsGood", "type"}].

// DayMark is how question went on day: "ON_TRACK", "OFF_TRACK", "SKIPPED" or "NONE".
func DayMark(question, day string) (mark string, err error) {
	defer guard(&err)
	var q stats.Question
	var d stats.Day
	if err := parse(question, &q, "a question"); err != nil {
		return "", err
	}
	if err := parse(day, &d, "a day"); err != nil {
		return "", err
	}
	if q.Type == "" {
		q.Type = stats.YesNo
	}
	return stats.DayMark(q, d), nil
}

func questionsAndResults(questions, results string) ([]stats.Question, map[string]stats.Day, error) {
	var qs []stats.Question
	var rs map[string]stats.Day
	if err := parse(questions, &qs, "a list of questions"); err != nil {
		return nil, nil, err
	}
	if err := parse(results, &rs, "results"); err != nil {
		return nil, nil, err
	}
	for i := range qs {
		if qs[i].Type == "" {
			qs[i].Type = stats.YesNo
		}
	}
	return qs, rs, nil
}

// DayOnTrack: was the day fully on track for these questions?
func DayOnTrack(questions, day string) (onTrack bool, err error) {
	defer guard(&err)
	qs, rs, err := questionsAndResults(questions, `{"d":`+day+`}`)
	if err != nil {
		return false, err
	}
	return stats.DayOnTrack(qs, rs["d"]), nil
}

// LoggedDays is the days (JSON list) that count, in their order, as a JSON list.
func LoggedDays(results, days string) (list string, err error) {
	defer guard(&err)
	var rs map[string]stats.Day
	var ds []string
	if err := parse(results, &rs, "results"); err != nil {
		return "", err
	}
	if err := parse(days, &ds, "a list of days"); err != nil {
		return "", err
	}
	out := stats.Logged(rs, ds)
	if out == nil {
		out = []string{}
	}
	return toJSON(out)
}

// Score is the on-track score (0–1) over days, or -1 when nothing was logged.
func Score(questions, results, days string) (score float64, err error) {
	defer guard(&err)
	qs, rs, err := questionsAndResults(questions, results)
	if err != nil {
		return 0, err
	}
	var ds []string
	if err := parse(days, &ds, "a list of days"); err != nil {
		return 0, err
	}
	if s, ok := stats.Score(qs, rs, ds); ok {
		return s, nil
	}
	return -1, nil
}

// AverageScore is the average of the known scores (a JSON list with nulls), or -1 with none.
func AverageScore(scores string) (avg float64, err error) {
	defer guard(&err)
	var s []*float64
	if err := parse(scores, &s, "a list of scores"); err != nil {
		return 0, err
	}
	if a, ok := stats.Average(s); ok {
		return a, nil
	}
	return -1, nil
}

// TimingDays is the days with timings, as JSON [{"day", "start" (or null), "steps"}].
func TimingDays(results, days string) (list string, err error) {
	defer guard(&err)
	var rs map[string]stats.Day
	var ds []string
	if err := parse(results, &rs, "results"); err != nil {
		return "", err
	}
	if err := parse(days, &ds, "a list of days"); err != nil {
		return "", err
	}
	out := stats.Timing(rs, ds)
	if out == nil {
		out = []stats.TimingDay{}
	}
	return toJSON(out)
}

// Median is the median of values (a JSON list of whole numbers, none negative), or -1 with none.
func Median(values string) (median int, err error) {
	defer guard(&err)
	var v []int
	if err := parse(values, &v, "a list of numbers"); err != nil {
		return 0, err
	}
	if m, ok := stats.Median(v); ok {
		return m, nil
	}
	return -1, nil
}

// Check-ins cross as JSON [{"id", "name", "category", "next" (ms or null), "score" (or null)}].

func items(s string) ([]grouping.Item, error) {
	var it []grouping.Item
	return it, parse(s, &it, "a list of check-ins")
}

func idsOf(items []grouping.Item) []string {
	out := []string{}
	for _, i := range items {
		out = append(out, i.ID)
	}
	return out
}

// GroupSort is the check-ins' ids sorted how ("custom", "next", "attention" or "name").
func GroupSort(checkins, how string) (ids string, err error) {
	defer guard(&err)
	it, err := items(checkins)
	if err != nil {
		return "", err
	}
	return toJSON(idsOf(grouping.Sort(it, how)))
}

type groupJSON struct {
	Name  string   `json:"name"`
	Items []string `json:"items"`
}

// GroupByCategory is the check-ins under a heading per category, as JSON [{"name", "items"
// (ids)}]; order is the remembered group order (keys, a JSON list).
func GroupByCategory(checkins, order string) (groups string, err error) {
	defer guard(&err)
	it, err := items(checkins)
	if err != nil {
		return "", err
	}
	var o []string
	if err := parse(order, &o, "a list of keys"); err != nil {
		return "", err
	}
	out := []groupJSON{}
	for _, g := range grouping.ByCategory(it, o) {
		out = append(out, groupJSON{g.Name, idsOf(g.Items)})
	}
	return toJSON(out)
}

// GroupKey is the key a group's place and folding are remembered by.
func GroupKey(category string) string { return grouping.Key(category) }

// GroupCategories is the categories in use, A–Z, as a JSON list.
func GroupCategories(checkins string) (list string, err error) {
	defer guard(&err)
	it, err := items(checkins)
	if err != nil {
		return "", err
	}
	out := grouping.Categories(it)
	if out == nil {
		out = []string{}
	}
	return toJSON(out)
}

// GroupMove is the group order (keys) after dragging the group at from to to in shown (names).
func GroupMove(shown string, from, to int) (keys string, err error) {
	defer guard(&err)
	var s []string
	if err := parse(shown, &s, "a list of names"); err != nil {
		return "", err
	}
	return toJSON(grouping.MoveGroup(s, from, to))
}

// GroupReorderWithin is the whole order (ids) after moving item from to to within group.
func GroupReorderWithin(all, group string, from, to int) (order string, err error) {
	defer guard(&err)
	var a, g []string
	if err := parse(all, &a, "a list of ids"); err != nil {
		return "", err
	}
	if err := parse(group, &g, "a list of ids"); err != nil {
		return "", err
	}
	return toJSON(grouping.ReorderWithin(a, g, from, to))
}

// GroupAllFolded: every group in groups (keys) is in folded.
func GroupAllFolded(groups, folded string) (all bool, err error) {
	defer guard(&err)
	var g, f []string
	if err := parse(groups, &g, "a list of keys"); err != nil {
		return false, err
	}
	if err := parse(folded, &f, "a list of keys"); err != nil {
		return false, err
	}
	return grouping.AllFolded(g, f), nil
}

type runStepJSON struct {
	State rundetect.State  `json:"state"`
	Event *rundetect.Event `json:"event"`
}

func runConfigAndState(config, state string) (rundetect.Config, rundetect.State, error) {
	c := rundetect.Default
	var s rundetect.State
	if config != "" {
		if err := parse(config, &c, "a run detector's config"); err != nil {
			return c, s, err
		}
	}
	if state != "" {
		if err := parse(state, &s, "a run detector's state"); err != nil {
			return c, s, err
		}
	}
	return c, s, nil
}

// RunStep is the run detector's next state and event (or null) as JSON {"state", "event"},
// after a step-counter reading (total at t) or a tick (at t). config and state are JSON ("" for
// the default config, and for a new detector).
func RunStep(config, state string, tick bool, t, total int64) (next string, err error) {
	defer guard(&err)
	c, s, err := runConfigAndState(config, state)
	if err != nil {
		return "", err
	}
	var e *rundetect.Event
	if tick {
		s, e = rundetect.Tick(c, s, t)
	} else {
		s, e = rundetect.Steps(c, s, t, total)
	}
	if s.Samples == nil {
		s.Samples = []rundetect.Sample{}
	}
	return toJSON(runStepJSON{s, e})
}

// RunCadence is steps a minute over the last window up to now.
func RunCadence(config, state string, now int64) (spm float64, err error) {
	defer guard(&err)
	c, s, err := runConfigAndState(config, state)
	if err != nil {
		return 0, err
	}
	return rundetect.Cadence(c, s, now), nil
}

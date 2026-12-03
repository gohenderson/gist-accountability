// Package rundetect notices runs from the phone's step counter (android/core RunDetector.kt),
// with no GPS. Running has a high, steady cadence (usually 150–180 steps a minute; brisk
// walking is about 100–130): a cadence of at least RunCadence for StartAfterMs starts a run,
// and EndAfterMs below it finishes it. Short dips don't end a run; a short dash doesn't start
// one.
//
// The detector is a state value: each step-counter reading or tick takes the state and gives
// the next state and maybe an event (CONTRACT.md, the same model as an open check-in). The app
// keeps the state.
package rundetect

// Config is the detector's thresholds.
type Config struct {
	RunCadence   int   `json:"runCadence"`
	WindowMs     int64 `json:"windowMs"`
	StartAfterMs int64 `json:"startAfterMs"`
	EndAfterMs   int64 `json:"endAfterMs"`
}

// Default is the thresholds Gist uses.
var Default = Config{140, 30_000, 60_000, 90_000}

// Sample is a reading: (time ms, the counter's running total).
type Sample [2]int64

// State is everything the detector remembers.
type State struct {
	Samples   []Sample `json:"samples"`
	Running   bool     `json:"running"`
	FastSince *int64   `json:"fastSince"`
	RunStart  int64    `json:"runStart"`
	LastFast  int64    `json:"lastFast"`
}

// Event is a run starting (At) or finishing (StartedAt to EndedAt).
type Event struct {
	Kind      string `json:"kind"` // "started" or "finished"
	At        int64  `json:"at,omitempty"`
	StartedAt int64  `json:"startedAt,omitempty"`
	EndedAt   int64  `json:"endedAt,omitempty"`
}

// Steps takes a reading of the counter (its running total at timeMs).
func Steps(c Config, s State, timeMs, total int64) (State, *Event) {
	samples := append([]Sample{}, s.Samples...)
	if n := len(samples); n > 0 && (total < samples[n-1][1] || timeMs < samples[n-1][0]) {
		samples = nil // the counter reset (a reboot)
	}
	samples = append(samples, Sample{timeMs, total})
	for len(samples) > 2 && samples[1][0] < timeMs-2*c.WindowMs {
		samples = samples[1:]
	}
	s.Samples = samples
	return evaluate(c, s, timeMs)
}

// Tick lets a run finish when no more steps come in.
func Tick(c Config, s State, nowMs int64) (State, *Event) { return evaluate(c, s, nowMs) }

// Cadence is steps a minute over the last window up to now; 0 until there's enough data.
func Cadence(c Config, s State, now int64) float64 {
	n := len(s.Samples)
	if n == 0 {
		return 0
	}
	latest := s.Samples[n-1]
	base := s.Samples[0]
	for i := n - 1; i >= 0; i-- {
		if s.Samples[i][0] <= now-c.WindowMs {
			base = s.Samples[i]
			break
		}
	}
	span := now - base[0]
	if span < c.WindowMs/2 {
		return 0
	}
	return float64(latest[1]-base[1]) * 60_000.0 / float64(span)
}

func evaluate(c Config, s State, now int64) (State, *Event) {
	fast := Cadence(c, s, now) >= float64(c.RunCadence)
	if !s.Running {
		if !fast {
			s.FastSince = nil
			return s, nil
		}
		if s.FastSince == nil {
			t := now
			s.FastSince = &t
		}
		since := *s.FastSince
		if now-since >= c.StartAfterMs {
			s.Running = true
			s.RunStart = since - c.WindowMs/2 // the cadence window lags a little behind
			s.LastFast = now
			return s, &Event{Kind: "started", At: s.RunStart}
		}
		return s, nil
	}
	if fast {
		s.LastFast = now
		return s, nil
	}
	if now-s.LastFast >= c.EndAfterMs {
		s.Running = false
		s.FastSince = nil
		return s, &Event{Kind: "finished", StartedAt: s.RunStart, EndedAt: s.LastFast}
	}
	return s, nil
}

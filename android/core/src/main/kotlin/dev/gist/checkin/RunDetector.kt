package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Notices runs from the phone's step counter, with no GPS and no Google Play services.
 * Running has a high, steady cadence (usually 150–180 steps a minute; brisk walking is
 * about 100–130), so: a cadence of at least [runCadence] for startAfterMs starts a run, and
 * endAfterMs below it (stopped, or back to walking) finishes it. Short dips (a traffic
 * light) don't end a run; a short dash for the bus doesn't start one.
 *
 * Feed it the counter's running total with [steps], and call [tick] now and then so a run
 * can finish even when no more steps come in. Times are wall-clock milliseconds.
 *
 * What it remembers is a [State] value: each reading gives the next state and maybe an event
 * ([step]), the same model as the Go core's (shared/core rundetect), so both cores can work from
 * the same state.
 */
class RunDetector(
    val runCadence: Int = 140,
    windowMs: Long = 30_000,
    startAfterMs: Long = 60_000,
    endAfterMs: Long = 90_000,
) {
    data class Config(val runCadence: Int, val windowMs: Long, val startAfterMs: Long, val endAfterMs: Long) {
        fun toJson(): JSONObject = JSONObject().put("runCadence", runCadence).put("windowMs", windowMs)
            .put("startAfterMs", startAfterMs).put("endAfterMs", endAfterMs)
    }

    /** Readings (time, total steps), whether running, since when it's been fast, the run's start and its last fast moment. */
    data class State(
        val samples: List<Pair<Long, Long>> = emptyList(),
        val running: Boolean = false,
        val fastSince: Long? = null,
        val runStart: Long = 0,
        val lastFast: Long = 0,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("samples", JSONArray(samples.map { JSONArray().put(it.first).put(it.second) }))
            .put("running", running).put("fastSince", fastSince ?: JSONObject.NULL).put("runStart", runStart).put("lastFast", lastFast)

        companion object {
            fun fromJson(o: JSONObject): State {
                val a = o.getJSONArray("samples")
                return State((0 until a.length()).map { a.getJSONArray(it).let { s -> s.getLong(0) to s.getLong(1) } },
                    o.getBoolean("running"), if (o.isNull("fastSince")) null else o.getLong("fastSince"), o.getLong("runStart"), o.getLong("lastFast"))
            }
        }
    }

    sealed class Event {
        data class Started(val at: Long) : Event()
        data class Finished(val startedAt: Long, val endedAt: Long) : Event() {
            val minutes: Int get() = ((endedAt - startedAt) / 60_000L).toInt()
        }
    }

    val config = Config(runCadence, windowMs, startAfterMs, endAfterMs)

    var state = State()
        private set

    val running: Boolean get() = state.running

    /** When the current run started (wall-clock ms), or null when not running. */
    val runStartedAt: Long? get() = if (state.running) state.runStart else null

    fun steps(timeMs: Long, total: Long): Event? = advance(false, timeMs, total)

    fun tick(nowMs: Long): Event? = advance(true, nowMs, 0)

    /** Steps per minute over the last window up to [now]; 0 until there's enough data. */
    fun cadence(now: Long): Double =
        GoCore.pick(GoCore.NUMBERS, { "runCadence $now" }, { cadence(config, state, now) }) { it.runCadence(config, state, now) }

    private fun advance(tick: Boolean, t: Long, total: Long): Event? {
        val before = state
        val (next, event) = GoCore.pick(GoCore.NUMBERS, { "runStep ${if (tick) "tick" else "steps"} $t" }, { step(config, before, tick, t, total) }) {
            it.runStep(config, before, tick, t, total)
        }
        state = next
        return event
    }

    companion object {
        /** The next state and maybe an event after a reading ([total] at [t]) or a tick (at [t]). */
        fun step(c: Config, s: State, tick: Boolean, t: Long, total: Long): Pair<State, Event?> {
            if (tick) return evaluate(c, s, t)
            var samples = s.samples
            val last = samples.lastOrNull()
            if (last != null && (total < last.second || t < last.first)) samples = emptyList() // counter reset (reboot)
            samples = samples + (t to total)
            while (samples.size > 2 && samples[1].first < t - 2 * c.windowMs) samples = samples.drop(1)
            return evaluate(c, s.copy(samples = samples), t)
        }

        fun cadence(c: Config, s: State, now: Long): Double {
            val latest = s.samples.lastOrNull() ?: return 0.0
            val base = s.samples.lastOrNull { it.first <= now - c.windowMs } ?: s.samples.first()
            val span = now - base.first
            if (span < c.windowMs / 2) return 0.0
            return (latest.second - base.second) * 60_000.0 / span
        }

        private fun evaluate(c: Config, s: State, now: Long): Pair<State, Event?> {
            val fast = cadence(c, s, now) >= c.runCadence
            if (!s.running) {
                if (!fast) return s.copy(fastSince = null) to null
                val since = s.fastSince ?: now
                if (now - since >= c.startAfterMs) {
                    val start = since - c.windowMs / 2 // the cadence window lags a little behind
                    return s.copy(fastSince = since, running = true, runStart = start, lastFast = now) to Event.Started(start)
                }
                return s.copy(fastSince = since) to null
            }
            if (fast) return s.copy(lastFast = now) to null
            if (now - s.lastFast >= c.endAfterMs) {
                return s.copy(running = false, fastSince = null) to Event.Finished(s.runStart, s.lastFast)
            }
            return s to null
        }
    }
}

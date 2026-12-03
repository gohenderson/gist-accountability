package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime
import java.time.ZonedDateTime

/** One upcoming ring: which time, when (epoch millis), and the day its answers count for. */
data class Occurrence(val time: AlarmTime, val at: Long, val day: String) {
    val timeKey: String get() = time.toString()
}

/** When check-ins ring: their next times, following each time's repeat rule. (Android's
 * AlarmScheduler and the iPhone app's alarms schedule what this works out.) */
object AlarmPlan {
    /** How far ahead [occurrences] looks (days): enough for any monthly date. */
    const val LOOK_AHEAD = 400

    /**
     * The next time strictly after [now] that it's [hour]:[minute] locally. A time in a
     * spring-forward gap moves forward by the gap; one that happens twice is its first
     * (shared/core CONTRACT.md, "Time"), the same rule as [occurrences].
     */
    fun nextTriggerMillis(hour: Int, minute: Int, now: ZonedDateTime = ZonedDateTime.now()): Long =
        GoCore.pick(GoCore.TIME, { "nextTrigger $hour:$minute ${now.toInstant()} ${now.zone}" }, { nextTriggerKotlin(hour, minute, now) }) {
            it.nextTrigger(hour, minute, now)
        }

    private fun nextTriggerKotlin(hour: Int, minute: Int, now: ZonedDateTime): Long {
        val date = now.toLocalDate()
        for (i in 0L..3L) {
            val at = ZonedDateTime.of(date.plusDays(i), LocalTime.of(hour, minute), now.zone)
            if (at.isAfter(now) || i == 3L) return at.toInstant().toEpochMilli()
        }
        error("unreachable")
    }

    /** What the Go core's plan is (shared/core plan): the check-in's times, repeat and day rule. */
    fun planJson(c: Checkin): String = JSONObject()
        .put("times", JSONArray(c.times.map { t ->
            JSONObject().put("hour", t.hour).put("minute", t.minute).put("days", t.days?.toJson() ?: JSONObject.NULL)
        }))
        .put("repeat", c.repeat.toJson()).put("aboutYesterday", c.aboutYesterday).toString()

    /**
     * The check-in's next [count] rings, soonest first, all strictly after [now], following its
     * repeat rule (looks up to ~13 months ahead, enough for any monthly date).
     */
    fun occurrences(c: Checkin, now: ZonedDateTime = ZonedDateTime.now(), count: Int = 8): List<Occurrence> =
        GoCore.pick(GoCore.TIME, { "occurrences ${c.id} ${now.toInstant()} ${now.zone} $count" }, { occurrencesKotlin(c, now, count) }) {
            it.occurrences(c, now, count)
        }

    private fun occurrencesKotlin(c: Checkin, now: ZonedDateTime, count: Int): List<Occurrence> {
        val out = mutableListOf<Occurrence>()
        if (c.times.isEmpty()) return out // only event triggers: no set times
        var date = now.toLocalDate()
        val last = date.plusDays(LOOK_AHEAD.toLong())
        while (out.size < count && !date.isAfter(last)) {
            for (t in c.times) {
                if (!c.daysFor(t).matchesKotlin(date)) continue // each time can have its own days
                val at = ZonedDateTime.of(date, LocalTime.of(t.hour, t.minute), now.zone)
                if (at.isAfter(now)) {
                    val local = at.toLocalDateTime()
                    out += Occurrence(t, at.toInstant().toEpochMilli(), Days.forAlarm(local.toLocalDate().toString(), local.hour, c.aboutYesterday))
                }
            }
            date = date.plusDays(1)
        }
        return out.sortedBy { it.at }.take(count)
    }

    /** The next ring that isn't [closed] (done early or skipped). */
    fun nextOccurrence(
        c: Checkin,
        now: ZonedDateTime = ZonedDateTime.now(),
        closed: (Occurrence) -> Boolean = { false },
    ): Occurrence? = occurrences(c, now).firstOrNull { !closed(it) }

    /** The soonest of the check-in's times, strictly after [now]. */
    /** [c]'s next ring that hasn't been done early or skipped in [store]. */
    fun nextOpenOccurrence(store: Store, c: Checkin, now: ZonedDateTime = ZonedDateTime.now()): Occurrence? =
        nextOccurrence(c, now) { store.isClosed(it.day, c.id, it.timeKey) }

    /** The next ring the start page shows for [c]: only when it's on and has times. */
    fun upcoming(store: Store, c: Checkin, now: ZonedDateTime = ZonedDateTime.now()): Occurrence? =
        if (c.enabled && c.times.isNotEmpty()) nextOpenOccurrence(store, c, now) else null

    fun nextTriggerMillis(c: Checkin, now: ZonedDateTime = ZonedDateTime.now()): Long? =
        occurrences(c, now, 1).firstOrNull()?.at

    /** The check-in's time closest to [at] (either direction, around midnight too). */
    fun nearestTime(c: Checkin, at: LocalTime = LocalTime.now()): AlarmTime =
        GoCore.pick(GoCore.TIME, { "nearestTime ${c.id} $at" }, { nearestTimeKotlin(c, at) }) { it.nearestTime(c, at) }

    private fun nearestTimeKotlin(c: Checkin, at: LocalTime): AlarmTime {
        val m = at.hour * 60 + at.minute
        if (c.times.isEmpty()) return AlarmTime(at.hour, at.minute) // event triggers only: "now"
        return c.times.minBy { t ->
            val d = Math.abs(t.hour * 60 + t.minute - m)
            minOf(d, 24 * 60 - d)
        }
    }
}

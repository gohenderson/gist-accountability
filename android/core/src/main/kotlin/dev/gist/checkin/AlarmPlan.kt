package dev.gist.checkin

import java.time.LocalTime
import java.time.ZonedDateTime

/** One upcoming ring: which time, when (epoch millis), and the day its answers count for. */
data class Occurrence(val time: AlarmTime, val at: Long, val day: String) {
    val timeKey: String get() = time.toString()
}

/** When check-ins ring: their next times, following each time's repeat rule. (Android's
 * AlarmScheduler and the iPhone app's alarms schedule what this works out.) */
object AlarmPlan {
    fun nextTriggerMillis(hour: Int, minute: Int, now: ZonedDateTime = ZonedDateTime.now()): Long {
        var t = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!t.isAfter(now)) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    /**
     * The check-in's next [count] rings, soonest first, all strictly after [now], following its
     * repeat rule (looks up to ~13 months ahead, enough for any monthly date).
     */
    fun occurrences(c: Checkin, now: ZonedDateTime = ZonedDateTime.now(), count: Int = 8): List<Occurrence> {
        val out = mutableListOf<Occurrence>()
        if (c.times.isEmpty()) return out // only event triggers: no set times
        var date = now.toLocalDate()
        val last = date.plusDays(400)
        while (out.size < count && !date.isAfter(last)) {
            for (t in c.times) {
                if (!c.daysFor(t).matches(date)) continue // each time can have its own days
                val at = ZonedDateTime.of(date, LocalTime.of(t.hour, t.minute), now.zone)
                if (at.isAfter(now)) {
                    out += Occurrence(t, at.toInstant().toEpochMilli(), Days.forAlarmNow(c.aboutYesterday, at.toLocalDateTime()))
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
    fun nearestTime(c: Checkin, at: LocalTime = LocalTime.now()): AlarmTime {
        val m = at.hour * 60 + at.minute
        if (c.times.isEmpty()) return AlarmTime(at.hour, at.minute) // event triggers only: "now"
        return c.times.minBy { t ->
            val d = Math.abs(t.hour * 60 + t.minute - m)
            minOf(d, 24 * 60 - d)
        }
    }
}

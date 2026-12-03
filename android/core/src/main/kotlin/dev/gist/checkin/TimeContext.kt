package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A time zone as the Go core takes it (shared/core zone, CONTRACT.md "Time"): the phone's own
 * offsets over a window, so the phone's zone database stays the authority on both platforms.
 * JSON {"zone", "offset" (seconds, at the window's start), "transitions": [{"at" (ms),
 * "offset"}]}.
 */
object TimeContext {
    /** Days before and after now the window covers: enough for AlarmPlan's look-ahead. */
    const val BEFORE_DAYS = 2L
    const val AFTER_DAYS = AlarmPlan.LOOK_AHEAD + 3L

    fun json(zone: ZoneId, from: Instant, to: Instant): String {
        val rules = zone.rules
        val transitions = JSONArray()
        var t = rules.nextTransition(from)
        while (t != null && t.instant.isBefore(to)) {
            transitions.put(JSONObject().put("at", t.instant.toEpochMilli()).put("offset", t.offsetAfter.totalSeconds))
            t = rules.nextTransition(t.instant)
        }
        return JSONObject().put("zone", zone.id).put("offset", rules.getOffset(from).totalSeconds)
            .put("transitions", transitions).toString()
    }

    /** The window around [now], in its zone. */
    fun around(now: ZonedDateTime): String =
        json(now.zone, now.toInstant().minusSeconds(BEFORE_DAYS * 86_400), now.toInstant().plusSeconds(AFTER_DAYS * 86_400))
}

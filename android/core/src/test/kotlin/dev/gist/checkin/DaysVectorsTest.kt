package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The shared Days test file (repo root shared/core/vectors/days.json), the one the Go core
 * (shared/core/gistcore) checks too: both cores must give the same days.
 */
class DaysVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/days.json").readText())

    @Test fun forAlarmMatchesTheSharedFile() {
        val cases = v.getJSONArray("forAlarm")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val date = c.getString("date")
            val hour = c.getInt("hour")
            val y = c.getBoolean("aboutYesterday")
            assertEquals("$date $hour $y", c.getString("day"), Days.forAlarm(date, hour, y))
            val now = LocalDate.parse(date).atTime(hour, 30)
            assertEquals("$date $hour $y (now)", c.getString("day"), Days.forAlarmNow(y, now))
        }
    }

    @Test fun lastMatchesTheSharedFile() {
        val cases = v.getJSONArray("last")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val want = c.getJSONArray("days").let { a -> (0 until a.length()).map { a.getString(it) } }
            val today = c.getString("today")
            assertEquals(today, want, Days.last(c.getInt("n"), today))
            assertEquals(today, want, Days.lastN(c.getInt("n"), LocalDate.parse(today)))
        }
    }

    @Test fun forAlarmNowAt4AmIsToday() {
        assertEquals("2026-12-02", Days.forAlarmNow(false, LocalDateTime.of(2026, 12, 2, 4, 0)))
        assertEquals("2026-12-01", Days.forAlarmNow(false, LocalDateTime.of(2026, 12, 2, 3, 59)))
    }
}

package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The shared test file for zones, repeat rules, alarm plans and triggers (repo root
 * shared/core/vectors/time.json, written by make_time.py from Python's zoneinfo), the one the
 * Go core checks too. The zone cases are also checked against java.time here: that's what
 * makes the rule in the file java.time's rule.
 */
class TimeVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/time.json").readText())

    private fun cases(name: String): List<JSONObject> = v.getJSONArray(name).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.also { assertTrue(name, it.isNotEmpty()) }
    }

    private fun zone(name: String): ZoneId = ZoneId.of(name)

    @Test fun javaTimesZonesMatchTheFile() {
        val zones = v.getJSONObject("zones")
        assertTrue(zones.length() > 0)
        for (name in zones.keys()) {
            val want = zones.getJSONObject(name)
            val first = want.getJSONArray("transitions").optJSONObject(0)
            // The file's window starts 2025-12-31 and ends 2028-01-02 (make_time.py).
            val got = JSONObject(TimeContext.json(zone(name), Instant.parse("2025-12-31T00:00:00Z"), Instant.parse("2028-01-02T00:00:00Z")))
            assertEquals(name, want.getInt("offset"), got.getInt("offset"))
            fun pairs(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).let { t -> t.getLong("at") to t.getInt("offset") } }
            assertEquals(name, pairs(want.getJSONArray("transitions")), pairs(got.getJSONArray("transitions")))
            if (first != null) assertTrue(first.getLong("at") > 0)
        }
    }

    @Test fun resolvingLocalTimesIsJavaTimesRule() = cases("resolve").forEach {
        val at = ZonedDateTime.of(LocalDate.parse(it.getString("date")), LocalTime.of(it.getInt("hour"), it.getInt("minute")), zone(it.getString("zone")))
        assertEquals(it.toString(), it.getLong("at"), at.toInstant().toEpochMilli())
    }

    @Test fun offsetsAndLocalTimes() {
        cases("offsets").forEach {
            assertEquals(it.toString(), it.getInt("offset"), zone(it.getString("zone")).rules.getOffset(Instant.ofEpochMilli(it.getLong("at"))).totalSeconds)
        }
        cases("locals").forEach {
            val l = LocalDateTime.ofInstant(Instant.ofEpochMilli(it.getLong("at")), zone(it.getString("zone")))
            val want = it.getJSONArray("local")
            assertEquals(it.toString(), listOf(want.getString(0), want.getInt(1), want.getInt(2)), listOf(l.toLocalDate().toString(), l.hour, l.minute))
        }
    }

    @Test fun repeatRules() = cases("repeat").forEach {
        val rule = Repeat.fromJson(it.optJSONObject("rule"))
        assertEquals(it.toString(), it.getBoolean("matches"), rule.matches(LocalDate.parse(it.getString("date"))))
    }

    private fun checkin(p: JSONObject): Checkin {
        val times = p.getJSONArray("times").let { a ->
            (0 until a.length()).map { i ->
                val t = a.getJSONObject(i)
                AlarmTime(t.getInt("hour"), t.getInt("minute"), t.optJSONObject("days")?.let { Repeat.fromJson(it) })
            }
        }
        return Checkin("c1", "Test", times = times, repeat = Repeat.fromJson(p.optJSONObject("repeat")), aboutYesterday = p.optBoolean("aboutYesterday"))
    }

    @Test fun alarmPlans() = cases("plans").forEach {
        val c = checkin(it.getJSONObject("plan"))
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.getLong("now")), zone(it.getString("zone")))
        val want = it.getJSONArray("occurrences").let { a ->
            (0 until a.length()).map { i -> a.getJSONObject(i).let { o -> Occurrence(c.times[o.getInt("time")], o.getLong("at"), o.getString("day")) } }
        }
        assertEquals(it.getString("about"), want, AlarmPlan.occurrences(c, now, it.getInt("count")))
    }

    @Test fun nextTriggerAndNearestTime() {
        cases("nextTrigger").forEach {
            val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.getLong("now")), zone(it.getString("zone")))
            assertEquals(it.toString(), it.getLong("at"), AlarmPlan.nextTriggerMillis(it.getInt("hour"), it.getInt("minute"), now))
        }
        cases("nearestTime").forEach {
            val c = checkin(JSONObject().put("times", it.getJSONArray("times")))
            val i = it.getInt("nearest")
            val want = if (i < 0) AlarmTime(it.getInt("hour"), it.getInt("minute")) else c.times[i]
            assertEquals(it.toString(), want, AlarmPlan.nearestTime(c, LocalTime.of(it.getInt("hour"), it.getInt("minute"))))
        }
    }

    private fun trigger(name: String) = Trigger.fromJson(v.getJSONObject("triggers").getJSONObject(name))

    @Test fun triggersAreReadAsTheFileSays() {
        val parsed = v.getJSONObject("parsedTriggers")
        for (name in parsed.keys()) {
            val w = parsed.getJSONObject(name)
            val t = trigger(name)
            assertEquals(name, w.getString("kind"), t.kind)
            assertEquals(name, w.getString("where"), t.where)
            assertEquals(name, w.getBoolean("oncePerDay"), t.oncePerDay)
            assertEquals(name, w.getInt("minRunMinutes"), t.minRunMinutes)
            assertEquals(name, if (w.isNull("windowStart")) null else w.getString("windowStart"), t.windowStart?.toString())
            assertEquals(name, if (w.isNull("windowEnd")) null else w.getString("windowEnd"), t.windowEnd?.toString())
            val p = w.optJSONObject("place")
            if (p == null) assertNull(name, t.place)
            else assertEquals(name, Place(p.getString("name"), p.getDouble("lat"), p.getDouble("lon"), p.getInt("radiusM")), t.place)
        }
    }

    @Test fun triggerEvents() = cases("events").forEach {
        val t = trigger(it.getString("trigger"))
        val c = Checkin("c1", "Test", events = listOf(t))
        val now = LocalDate.parse(it.getString("date")).atTime(it.getInt("hour"), it.getInt("minute"))
        val r = it.getBoolean("rangToday")
        val m = it.toString()
        assertEquals(m, it.getBoolean("inWindow"), Trigger.inWindow(t, now.toLocalTime()))
        assertEquals(m, it.getBoolean("conditions"), Trigger.conditionsHold(t, now, r))
        assertEquals(m, it.getBoolean("arrive"), Trigger.placeEventRings(c, t, true, now, r))
        assertEquals(m, it.getBoolean("leave"), Trigger.placeEventRings(c, t, false, now, r))
        assertEquals(m, it.getBoolean("runStart"), Trigger.runEventRings(c, t, null, now, r))
        assertEquals(m, it.getBoolean("runEnd15"), Trigger.runEventRings(c, t, 15, now, r))
        assertEquals(m, it.getBoolean("runEnd25"), Trigger.runEventRings(c, t, 25, now, r))
        assertEquals(m, it.getBoolean("runFor10"), Trigger.runProgressRings(c, t, 10, now, r))
        assertEquals(m, it.getBoolean("runFor30"), Trigger.runProgressRings(c, t, 30, now, r))
        val off = c.copy(enabled = false)
        assertTrue(m, !Trigger.placeEventRings(off, t, true, now, r) && !Trigger.runEventRings(off, t, null, now, r) &&
            !Trigger.runProgressRings(off, t, 30, now, r))
    }

    @Test fun locationDistanceAndCoordinates() {
        cases("location").forEach {
            val place = Place.fromJson(it.optJSONObject("place"))
            val d = if (it.isNull("distanceM")) null else it.getDouble("distanceM")
            assertEquals(it.toString(), it.getBoolean("allows"), Trigger.locationAllows(it.getString("where"), place, d))
        }
        cases("distance").forEach {
            val a = it.getJSONArray("from")
            val b = it.getJSONArray("to")
            val got = Trigger.distanceM(a.getDouble(0), a.getDouble(1), b.getDouble(0), b.getDouble(1))
            assertEquals(it.toString(), it.getDouble("distanceM"), got, 1e-6 * maxOf(1.0, got))
        }
        cases("coordinates").forEach {
            val want = it.optJSONArray("coordinates")?.let { a: JSONArray -> a.getDouble(0) to a.getDouble(1) }
            assertEquals(it.getString("text"), want, Place.parseCoordinates(it.getString("text")))
        }
    }
}

package dev.gist.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import gistcore.Gistcore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Gist's Go core on the phone: gomobile's library loads and answers the shared test files
 * (shared/core/vectors), and debug builds run it beside the Kotlin core with no differences.
 */
@RunWith(AndroidJUnit4::class)
class GoCoreOnPhoneTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    /** From the test APK's assets (shared/core/vectors), not the app's. */
    private fun vectors(name: String) =
        JSONObject(TestEnv.instrumentation.context.assets.open(name).bufferedReader().readText())

    @Test fun theGoCoreLoadsAndHasAVersion() {
        assertEquals("1", Gistcore.version())
    }

    @Test fun debugBuildsCompareBothCores() {
        assertTrue(GoCore.go is GoCoreOnPhone)
        assertEquals(GoCore.Use.BOTH, GoCore.default)
    }

    @Test fun daysMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("days.json")
        val forAlarm = v.getJSONArray("forAlarm")
        for (i in 0 until forAlarm.length()) {
            val c = forAlarm.getJSONObject(i)
            assertEquals(c.toString(), c.getString("day"),
                go.dayForAlarm(c.getString("date"), c.getInt("hour"), c.getBoolean("aboutYesterday")))
        }
        val last = v.getJSONArray("last")
        for (i in 0 until last.length()) {
            val c = last.getJSONObject(i)
            val want = c.getJSONArray("days").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(c.toString(), want, go.lastDays(c.getInt("n"), c.getString("today")))
        }
    }

    @Test fun aBadDayIsAnErrorNotACrash() {
        val e = runCatching { Gistcore.dayForAlarm("not a day", 9, false) }.exceptionOrNull()
        assertTrue(e is Exception)
    }

    @Test fun daysThroughBothCoresLeaveNoDifferences() {
        Days.lastN(40)
        Days.lastN(3, LocalDate.of(2028, 3, 1))
        Days.forAlarmNow(true)
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
        assertTrue(GoCoreLog.lastLoad(ctx) != null || GoCoreLog.loadedMs != null)
    }

    @Test fun aDifferenceIsKeptForDiagnostics() {
        val before = GoCore.go
        try {
            GoCore.go = object : GoCoreCalls {
                override fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean) = "1999-01-01"
                override fun lastDays(n: Int, today: String) = emptyList<String>()
            }
            Days.forAlarm("2026-12-02", 9, false)
            Days.forAlarmNow(false)
            val d = GoCoreLog.differences(ctx).single()
            assertEquals(GoCore.DAYS, d.getString("piece"))
            assertEquals("1999-01-01", d.getString("go"))
        } finally {
            GoCore.go = before
            GoCoreLog.clear(ctx)
        }
    }

    @Test fun onlyTheLastFewDifferencesAreKept() {
        repeat(GoCoreLog.KEEP + 3) { GoCoreLog.difference(ctx, GoCore.Difference("days", "$it", "a", "b")) }
        val kept = GoCoreLog.differences(ctx)
        assertEquals(GoCoreLog.KEEP, kept.size)
        assertEquals("${GoCoreLog.KEEP + 2}", kept[0].getString("input"))
        GoCoreLog.clear(ctx)
    }

    @Test fun alarmTimingIsKept() {
        AlarmTiming.received()
        AlarmTiming.sounded(ctx)
        val e = GoCoreLog.alarms(ctx).first()
        assertTrue(e.getLong("ms") >= 0)
        assertTrue(AlarmTiming.describe(e).contains(" ms"))
        AlarmTiming.sounded(ctx) // once per alarm
        assertEquals(1, GoCoreLog.alarms(ctx).size)
    }
}

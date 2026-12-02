package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Rings set off by a place or a run, on the JVM: which check-ins ring when you arrive or leave,
 * when a run starts or finishes (long enough), and "N minutes into a run" once per run, with
 * "at most once a day". As the iPhone's RingingTests. The emulator's PlaceTriggerTest and
 * MovementAndPracticeTest ring them through the receivers.
 */
class RingingEventsTest {
    private val clock = TestClock(1_800_000_000_000)
    private val store = Store(GistDb(JdbcSql.open()), "", clock)
    private val ringing = Ringing(store, clock)
    /** Friday 15 January 2027, noon. */
    private val noon = LocalDateTime.of(2027, 1, 15, 12, 0)
    private val day = "2027-01-15"
    private val gym = Place("Gym", 40.7128, -74.0060, 200)

    private fun checkin(id: String, vararg events: Trigger) =
        Checkin(id = id, name = id, times = emptyList(), enabled = true, events = events.toList())

    @Test
    fun arrivingRingsAnArrivalOnceADay() {
        store.checkins = listOf(checkin("g", Trigger(Trigger.ARRIVE, gym)))
        assertNull("leaving doesn't ring an arrival", ringing.placeCrossed("g", 0, entering = false, now = noon))
        assertEquals("g", ringing.placeCrossed("g", 0, entering = true, now = noon)?.id)
        store.markRang(day, "g", "12:00")
        assertNull("once a day", ringing.placeCrossed("g", 0, entering = true, now = noon.plusHours(2)))
        assertEquals("the next day again", "g", ringing.placeCrossed("g", 0, entering = true, now = noon.plusDays(1))?.id)
        assertNull("no such trigger", ringing.placeCrossed("g", 3, entering = true, now = noon))
        assertNull("no such check-in", ringing.placeCrossed("gone", 0, entering = true, now = noon))
    }

    @Test
    fun outsideItsTimeWindowNothingRings() {
        store.checkins = listOf(checkin("g", Trigger(Trigger.ARRIVE, gym, windowStart = AlarmTime(14, 0), windowEnd = AlarmTime(15, 0))))
        assertNull(ringing.placeCrossed("g", 0, entering = true, now = noon))
        assertEquals("g", ringing.placeCrossed("g", 0, entering = true, now = noon.withHour(14).withMinute(30))?.id)
    }

    @Test
    fun aSkipDoesntCountAsRungButWaitingDoes() {
        val c = checkin("g", Trigger(Trigger.ARRIVE, gym))
        store.checkins = listOf(c)
        store.markSkipped(day, "g", "07:00")
        assertTrue(!ringing.rangToday(c, day))
        store.addPending(Pending("g", day, "07:00", practice = true))
        assertTrue("a test ring isn't it", !ringing.rangToday(c, day))
        store.addPending(Pending("g", day, "07:00"))
        assertTrue(ringing.rangToday(c, day))
    }

    @Test
    fun runsStartingAndFinishingLongEnough() {
        store.checkins = listOf(
            checkin("start", Trigger(Trigger.RUN_START)),
            checkin("end", Trigger(Trigger.RUN_END, minRunMinutes = 10)),
            checkin("place", Trigger(Trigger.ARRIVE, gym)),
        )
        assertEquals(listOf("start"), ringing.runEvent(null, noon).map { it.id })
        assertTrue("too short", ringing.runEvent(6, noon).isEmpty())
        assertEquals(listOf("end"), ringing.runEvent(12, noon).map { it.id })
    }

    @Test
    fun partwayIntoARunRingsOncePerRun() {
        store.checkins = listOf(checkin("v", Trigger(Trigger.RUN_FOR, minRunMinutes = 30, oncePerDay = false)))
        val fired = mutableSetOf<String>()
        assertTrue("not yet", ringing.runProgress(29, fired, now = noon).isEmpty())
        assertEquals(listOf("v"), ringing.runProgress(30, fired, now = noon).map { it.id })
        assertTrue("once per run", ringing.runProgress(31, fired, now = noon).isEmpty())
        // The next run (the caller clears the set when a run starts) hears it again.
        fired.clear()
        assertEquals(listOf("v"), ringing.runProgress(30, fired, "work/", noon).map { it.id })
        assertEquals(setOf("work/" + Ringing.milestoneKey(store.checkin("v")!!, 0, store.checkin("v")!!.runEvents[0])), fired)
    }

    @Test
    fun aRingFromAnEventIsForNow() {
        val c = checkin("g").copy(aboutYesterday = true)
        assertEquals("2027-01-14" to "12:05", ringing.eventSlot(c, noon.withMinute(5)))
        assertEquals("before 4 AM it's the day before", "2027-01-14" to "03:00", ringing.eventSlot(checkin("h"), noon.withHour(3)))
    }
}

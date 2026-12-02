package dev.gist.checkin

import dev.gist.checkin.Ringing.Fired
import dev.gist.checkin.Ringing.Rang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate

/**
 * When an alarm goes off, on the JVM: what's logged, what waits, and how it rings (sound,
 * silent, spoken, or first checking where you are); Snooze and Dismiss for soft ones, and
 * answers from another device. The emulator's alarm tests drive the receivers and the screen.
 */
class RingingTest {
    private val clock = TestClock(1_800_000_000_000)
    private val store = Store(GistDb(JdbcSql.open()), "", clock)
    private val ringing = Ringing(store, clock)
    private val day = "2027-01-15"
    private val date = LocalDate.parse(day)
    private val home = Place("Home", 52.0, 4.0, radiusM = 100)

    private fun checkin(id: String = "c", commitment: String = Checkin.STRICT, sound: String? = null, times: List<AlarmTime> = listOf(AlarmTime(12, 0))) =
        Checkin(id = id, name = id, times = times, enabled = true, commitment = commitment, soundUri = sound)

    private fun has(vararg c: Checkin) {
        store.checkins = c.toList()
    }

    private fun fire(id: String = "c", test: Boolean = false, fromPlace: Boolean = false, placeEvent: Boolean = false) =
        ringing.fired(id, day, "12:00", test, fromPlace, placeEvent, date)

    @Test
    fun aStrictAlarmSoundsAndWaits() {
        has(checkin())
        val fired = fire() as Fired.Rings
        val p = Pending("c", day, "12:00")
        assertEquals(Rang.Sound(store.checkin("c")!!, p), fired.rang)
        assertEquals(listOf(p), store.pending)
        assertEquals(SlotResult.RANG, store.result(day, "c", "12:00")!!.status)
        assertEquals(clock.now(), store.result(day, "c", "12:00")!!.rangAt)
        assertTrue(ringing.mustAnswer)
    }

    @Test
    fun aDeletedOrClosedOneStaysQuiet() {
        assertEquals(Fired.Gone, fire("gone"))
        has(checkin())
        store.markSkipped(day, "c", "12:00")
        assertEquals(Fired.Closed, fire())
        assertTrue(store.pending.isEmpty())
        // A test ring still rings.
        assertTrue((fire(test = true) as Fired.Rings).rang is Rang.Sound)
    }

    @Test
    fun aTestRingLogsNothing() {
        has(checkin())
        val rang = (fire(test = true) as Fired.Rings).rang as Rang.Sound
        assertTrue(rang.pending.practice)
        assertNull(store.result(day, "c", "12:00"))
        assertFalse("a test can be left", ringing.mustAnswer)
    }

    @Test
    fun noAlarmSoundOrNotRingingHereIsSilent() {
        has(checkin(sound = Checkin.QUIET))
        assertTrue((fire() as Fired.Rings).rang is Rang.Silent)
        assertEquals(1, store.pending.size)
        has(checkin("d"))
        store.ringHere = false
        assertTrue((fire("d") as Fired.Rings).rang is Rang.Silent)
        assertTrue("a test still sounds", (fire("d", test = true) as Fired.Rings).rang is Rang.Sound)
        assertFalse("nothing sounds here", ringing.mustAnswer)
    }

    @Test
    fun aVoiceIsSpokenAndLoggedDone() {
        has(checkin(commitment = Checkin.VOICE))
        assertTrue((fire() as Fired.Rings).rang is Rang.Speak)
        assertTrue(store.pending.isEmpty())
        assertEquals(SlotResult.DONE, store.result(day, "c", "12:00")!!.status)
        assertEquals("once a day", Fired.Closed, fire())
        assertTrue("a place can say it again", (fire(placeEvent = true) as Fired.Rings).rang is Rang.Speak)
    }

    @Test
    fun onlyAtAPlaceChecksWhereYouAreFirst() {
        val at = AlarmTime(12, 0, where = Trigger.AT, place = home)
        has(checkin(times = listOf(at)))
        assertEquals(Fired.Locate(listOf(at)), fire())
        assertTrue("nothing logged yet", store.pending.isEmpty())
        // Far away: skipped, shown as "–".
        assertNull(ringing.placeChecked("c", day, "12:00", listOf(at)) { 5_000.0 })
        assertEquals(SlotResult.SKIPPED, store.result(day, "c", "12:00")!!.status)
        store.clearResult(day, "c", "12:00")
        // There: it rings.
        assertTrue(ringing.placeChecked("c", day, "12:00", listOf(at)) { 20.0 } is Rang.Sound)
        // Set off by the place, or a snooze of one that passed: no check.
        store.clearResult(day, "c", "12:00")
        assertTrue(fire(fromPlace = true) is Fired.Rings)
    }

    @Test
    fun anotherDaysTimeIsntCheckedForAPlace() {
        // At home on Saturdays only; this is a Friday, so that time isn't due: no place check.
        val at = AlarmTime(12, 0, days = Repeat.weekly(setOf(java.time.DayOfWeek.SATURDAY.value)), where = Trigger.AT, place = home)
        has(checkin(times = listOf(at)))
        assertTrue(fire() is Fired.Rings)
    }

    @Test
    fun theTimeAndDayAreAsArmedOrTheNearest() {
        val c = checkin(times = listOf(AlarmTime(7, 30)))
        assertEquals("09:15", ringing.timeOf(c, "09:15"))
        assertEquals("07:30", ringing.timeOf(c, "not a time"))
        assertEquals("07:30", ringing.timeOf(c, null))
        assertEquals("2027-02-01", ringing.dayOf(c, "2027-02-01"))
        assertEquals(Days.forAlarmNow(false, java.time.Instant.ofEpochMilli(clock.now())
            .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()), ringing.dayOf(c, null))
    }

    @Test
    fun aSoftAlarmIsDismissedOrSnoozed() {
        has(checkin(commitment = Checkin.SOFT), checkin("strict"))
        val p = ((fire() as Fired.Rings).rang as Rang.Sound).pending
        assertFalse("soft: can be left", ringing.mustAnswer)
        val snoozed = ringing.snooze(p)
        assertEquals("c", snoozed!!.id)
        assertTrue(store.pending.isEmpty())
        assertEquals("snoozing isn't an answer", SlotResult.RANG, store.result(day, "c", "12:00")!!.status)

        store.addPending(p)
        assertEquals("c", ringing.dismiss(p)!!.id)
        assertTrue(store.pending.isEmpty())
        assertEquals(SlotResult.DISMISSED, store.result(day, "c", "12:00")!!.status)

        // A strict one only when asked (its device doesn't ring).
        val q = ((fire("strict") as Fired.Rings).rang as Rang.Sound).pending
        assertNull(ringing.snooze(q))
        assertNull(ringing.dismiss(q))
        assertEquals(listOf(q), store.pending)
        assertTrue(ringing.dismiss(q, evenStrict = true) != null)
        assertTrue(store.pending.isEmpty())
    }

    @Test
    fun dismissingASoftTaskFinishesIt() {
        has(checkin(commitment = Checkin.SOFT).copy(task = true))
        val p = ((fire() as Fired.Rings).rang as Rang.Sound).pending
        assertTrue(ringing.dismiss(p)!!.taskDone)
    }

    @Test
    fun dismissingATestLogsNothing() {
        has(checkin(commitment = Checkin.SOFT))
        val p = ((fire(test = true) as Fired.Rings).rang as Rang.Sound).pending
        ringing.dismiss(p)
        assertNull(store.result(day, "c", "12:00"))
        assertTrue(store.pending.isEmpty())
    }

    @Test
    fun answeredElsewhereStopsWaiting() {
        has(checkin(), checkin("d"))
        fire()
        fire("d")
        ringing.closedElsewhere(listOf(Pending("c", day, "12:00")))
        assertEquals(listOf("d"), store.pending.map { it.checkinId })
    }
}

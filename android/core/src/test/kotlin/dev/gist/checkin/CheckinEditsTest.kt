package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * The edit pages' rules on the JVM: turning on and off, tasks, times and triggers (and
 * changing their kind), sharing, notes, questions and deleting. The emulator's edit page tests
 * drive the pages.
 */
class CheckinEditsTest {
    private val home = Place("Home", 52.0, 4.0)
    private val weekdays = Repeat.weekly(setOf(1, 2, 3, 4, 5))
    private val today = LocalDate.of(2027, 1, 15)

    private fun checkin(vararg times: AlarmTime, events: List<Trigger> = emptyList()) =
        Checkin(id = "c", name = "Morning", times = times.toList(), events = events, enabled = false, repeat = weekdays)

    @Test
    fun turningATaskBackOnPutsItBackOnTheList() {
        val done = checkin().copy(task = true, doneAt = 5L)
        assertNull(CheckinEdits.setEnabled(done, true).doneAt)
        assertEquals("off keeps when it was done", 5L, CheckinEdits.setEnabled(done.copy(enabled = true), false).doneAt)
        assertFalse(CheckinEdits.setTask(done, false).isTask)
        assertNull(CheckinEdits.setTask(done, true).doneAt)
    }

    @Test
    fun timesStayInOrderWithoutRepeatsAndTurnItOn() {
        val c = checkin(AlarmTime(9, 0, days = Repeat.EVERY_DAY))
        assertEquals(AlarmTime(10, 0), CheckinEdits.newTimeStart(c))
        assertEquals(AlarmTime(7, 0), CheckinEdits.newTimeStart(checkin()))
        val added = CheckinEdits.setTime(c, null, 7, 30)
        assertTrue(added.enabled)
        assertEquals(listOf(AlarmTime(7, 30), AlarmTime(9, 0, days = Repeat.EVERY_DAY)), added.times)
        // Changed: keeps its own days; now the same as another, it's there once.
        val changed = CheckinEdits.setTime(added, 1, 21, 15)
        assertEquals(AlarmTime(21, 15, days = Repeat.EVERY_DAY), changed.times.last())
        assertEquals(1, CheckinEdits.setTime(checkin(AlarmTime(7, 0), AlarmTime(8, 0)), 1, 7, 0).times.size)
        assertEquals(listOf(AlarmTime(8, 0)), CheckinEdits.removeTime(checkin(AlarmTime(7, 0), AlarmTime(8, 0)), 0).times)
        assertSame("no such time: unchanged", c, CheckinEdits.editTime(c, 4) { it.copy(hour = 1) })
        assertEquals(Trigger.AT, CheckinEdits.editTime(c, 0) { it.copy(where = Trigger.AT, place = home) }.times[0].where)
    }

    @Test
    fun aNewTriggerIsAnHourAfterTheLast() {
        val first = CheckinEdits.addTrigger(checkin(), today, LocalTime.NOON)
        assertEquals(listOf(AlarmTime(7, 0, days = weekdays)), first.times)
        assertTrue(first.enabled)
        assertEquals(AlarmTime(8, 0, days = weekdays), CheckinEdits.addTrigger(first, today, LocalTime.NOON).times.last())
        assertEquals("wraps past midnight", 0, CheckinEdits.addTrigger(checkin(AlarmTime(23, 0)), today, LocalTime.NOON).times[0].hour)
        // A task's rings once: today if it's still ahead, else tomorrow.
        val task = checkin(AlarmTime(9, 0)).copy(task = true)
        assertEquals(Repeat.once(today.plusDays(1)), CheckinEdits.addTrigger(task, today, LocalTime.NOON).times.last().days)
        assertEquals(Repeat.once(today), CheckinEdits.addTrigger(task, today, LocalTime.of(6, 0)).times.last().days)
        assertEquals(today, CheckinEdits.nextDate(null, today, LocalTime.MAX))
    }

    @Test
    fun aTimeBecomesAPlaceEventKeepingItsDaysAndPlace() {
        val c = checkin(AlarmTime(7, 0), AlarmTime(8, 0, days = Repeat.EVERY_DAY, where = Trigger.AT, place = home))
        assertEquals(Trigger.TIME, CheckinEdits.kindOf(c, 1))
        val (arrive, j) = CheckinEdits.changeKind(c, 1, Trigger.ARRIVE)
        assertEquals(listOf(AlarmTime(7, 0)), arrive.times)
        assertEquals(0, j)
        val ev = arrive.events.single()
        assertEquals(Trigger.ARRIVE, ev.kind)
        assertEquals(Repeat.EVERY_DAY, ev.days)
        assertEquals(home, ev.place)
        assertEquals(Trigger.ARRIVE, CheckinEdits.kindOf(arrive, 1))
        // A time without its own days takes the check-in's; a run has no place.
        val run = CheckinEdits.changeKind(c, 0, Trigger.RUN_FOR).first.events.single()
        assertEquals(weekdays, run.days)
        assertNull(run.place)
        assertEquals(Trigger.DEFAULT_RUN_FOR, run.minRunMinutes)
    }

    @Test
    fun anEventBecomesATimeOrAnotherEvent() {
        val window = Trigger(kind = Trigger.RUN_END, days = weekdays, windowStart = AlarmTime(6, 30), windowEnd = AlarmTime(9, 0), minRunMinutes = 20)
        val c = checkin(AlarmTime(12, 0), events = listOf(window, Trigger(kind = Trigger.LEAVE, place = home)))
        val (timed, none) = CheckinEdits.changeKind(c, 1, Trigger.TIME)
        assertNull(none)
        assertEquals(listOf(AlarmTime(6, 30, days = weekdays), AlarmTime(12, 0)), timed.times)
        assertEquals(listOf(Trigger.LEAVE), timed.events.map { it.kind })
        assertEquals("no window: 7:00", 7, CheckinEdits.changeKind(c, 2, Trigger.TIME).first.times.first().hour)
        val (runFor, j) = CheckinEdits.changeKind(c, 1, Trigger.RUN_FOR)
        assertEquals(0, j)
        assertEquals(Trigger.DEFAULT_RUN_FOR, runFor.events[0].minRunMinutes)
        assertEquals("a minimum run doesn't carry over", 0, CheckinEdits.changeKind(c, 1, Trigger.RUN_START).first.events[0].minRunMinutes)
        assertEquals("the same kind: unchanged", c to 1, CheckinEdits.changeKind(c, 2, Trigger.LEAVE))
        assertEquals(listOf(Trigger.LEAVE), CheckinEdits.removeEvent(c, 0).events.map { it.kind })
        assertSame(c, CheckinEdits.editEvent(c, 7) { it.copy(oncePerDay = true) })
    }

    @Test
    fun sharingChangesOnlyTheConnectionsListed() {
        val c = checkin().copy(sharedWith = setOf("jess", "away"))
        assertEquals(setOf("away", "sam"), CheckinEdits.shareWith(c, listed = setOf("jess", "sam"), chosen = setOf("sam")).sharedWith)
        assertEquals(setOf("away"), CheckinEdits.shareWith(c, listed = setOf("jess"), chosen = emptySet()).sharedWith)
        // Unshared from the one who could do it: anyone can.
        val jessOnly = c.copy(assignee = "jess")
        assertEquals("", CheckinEdits.shareWith(jessOnly, listed = setOf("jess"), chosen = emptySet()).assignee)
        assertEquals("jess", CheckinEdits.shareWith(jessOnly, listed = setOf("jess", "sam"), chosen = setOf("jess")).assignee)
        assertEquals("only you stays", Store.ASSIGN_ME,
            CheckinEdits.shareWith(c.copy(assignee = Store.ASSIGN_ME), listed = setOf("jess"), chosen = emptySet()).assignee)
    }

    @Test
    fun aNewNoteIsInTheSameCategory() {
        val n = CheckinEdits.newNote(checkin().copy(category = "Health"), "n1")
        assertEquals("n1", n.id)
        assertEquals("Note for Morning", n.name)
        assertEquals("Health", n.category)
        assertTrue(n.isNote)
    }

    @Test
    fun questionsAreAddedChangedMovedAndRemoved() {
        var s = StepConfig("q", Steps.QUESTIONS)
        s = CheckinEdits.saveQuestion(s, null, "  Slept well? ", true, Question.YES_NO) { "a" }
        s = CheckinEdits.saveQuestion(s, null, "Weight", false, Question.NUMBER) { "b" }
        assertEquals(listOf(Question("a", "Slept well?", true), Question("b", "Weight", false, Question.NUMBER)), s.questions)
        assertSame("empty: unchanged", s, CheckinEdits.saveQuestion(s, null, "  ", true, Question.YES_NO))
        s = CheckinEdits.saveQuestion(s, s.questions[0], "Slept 7 hours?", false, Question.YES_NO)
        assertEquals(Question("a", "Slept 7 hours?", false), s.questions[0])
        s = CheckinEdits.moveQuestionUp(s, 1)
        assertEquals(listOf("b", "a"), s.questions.map { it.id })
        assertEquals("the first stays", s, CheckinEdits.moveQuestionUp(s, 0))
        assertEquals(listOf("a"), CheckinEdits.removeQuestion(s, "b").questions.map { it.id })
    }

    @Test
    fun deletingTakesItOffWhatsWaiting() {
        val store = Store(GistDb(JdbcSql.open()), "", TestClock(1_800_000_000_000))
        store.checkins = listOf(checkin(AlarmTime(7, 0)), checkin().copy(id = "d"))
        store.addPending(Pending("c", "2027-01-15", "07:00"))
        store.addPending(Pending("d", "2027-01-15", "07:00"))
        CheckinEdits.delete(store, "c")
        assertEquals(listOf("d"), store.checkins.map { it.id })
        assertEquals(listOf("d"), store.pending.map { it.checkinId })
    }
}

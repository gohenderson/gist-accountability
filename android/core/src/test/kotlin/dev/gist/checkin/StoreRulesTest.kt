package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Rules kept by the Store, on the JVM: follow-ups, notes, tasks (and the backlog), times with
 * their own days, soft results and backups' version. Moved from the emulator's FollowUpTest,
 * NotesTest, TaskTest, PerTimeDaysTest, SoftAlarmTest and VoiceTest, which keep the pages.
 */
class StoreRulesTest {
    private val clock = TestClock(System.currentTimeMillis())
    private val db = GistDb(JdbcSql.open())
    private val store = Store(db, "", clock)

    private fun checkin(id: String, name: String = id, questions: List<Question> = emptyList()) = Checkin(
        id = id, name = name, times = listOf(AlarmTime(12, 0)), enabled = true,
        steps = if (questions.isEmpty()) emptyList() else listOf(StepConfig("q", Steps.QUESTIONS, questions = questions)),
    )

    private fun task(id: String = "t", name: String = "Call John", date: LocalDate = LocalDate.now()) =
        checkin(id, name).let { it.copy(task = true, category = "Tasks", times = it.times.map { t -> t.copy(days = Repeat.once(date)) }) }

    // ------------------------------------------------------------ follow-ups

    @Test
    fun aFollowUpCopiesTheTaskButNotItsTimes() {
        val src = Library.task("patch").copy(
            name = "Sand the pool patch", description = "Use the 120 grit.", category = "Pool", timeCommitment = "hours",
            enabled = true, steps = listOf(StepConfig("s1", Steps.MATH, mathCount = 2)),
            times = listOf(AlarmTime(9, 0, Repeat.once(LocalDate.now().plusDays(1)))),
        )
        store.checkins = listOf(checkin("other", "Other"), src, checkin("last", "Last"))
        val f = store.createFollowUp("patch", active = false, newId = "f1")!!
        assertEquals("(Follow-Up) Sand the pool patch", f.name)
        assertEquals("Use the 120 grit.", f.description)
        assertEquals("Pool", f.category)
        assertEquals("hours", f.timeCommitment)
        assertEquals(src.commitment, f.commitment)
        assertEquals(Checkin.QUIET, f.soundUri)
        assertEquals(Steps.MATH, f.steps.single().kind)
        assertFalse("the steps get their own ids", f.steps.single().id == "s1")
        assertTrue("no set time", f.times.isEmpty() && f.events.isEmpty())
        assertTrue(f.isTask)
        assertTrue("in the backlog", f.inBacklog)
        assertEquals("patch", f.followsUp)
        assertNull(f.doneAt)
        // Right after the task it follows.
        assertEquals(listOf("other", "patch", "f1", "last"), store.checkins.map { it.id })
        assertEquals(listOf("f1"), store.followUpsOf("patch").map { it.id })
        assertEquals("patch", store.checkin("f1")!!.followsUp)
        // Today's list, and a follow-up of a follow-up keeps one prefix.
        val g = store.createFollowUp("f1", active = true, newId = "f2")!!
        assertTrue(g.enabled)
        assertEquals("(Follow-Up) Sand the pool patch", g.name)
        assertEquals("f1", g.followsUp)
    }

    // ------------------------------------------------------------ notes

    @Test
    fun notesAndTheirLinksAreKeptAndSynced() {
        val rules = Library.note("n").copy(name = "Laundry rules", description = "Low heat")
        val task = Library.task("t").copy(name = "Wash", seeNote = "n")
        store.checkins = listOf(task, rules)
        // The database.
        val back = Store(db, "", clock).checkins
        assertTrue(back.single { it.id == "n" }.isNote)
        assertEquals("n", back.single { it.id == "t" }.seeNote)
        // What goes to your devices, people and backups.
        val json = store.checkinToJson(rules)
        assertTrue(json.getBoolean("note"))
        val again = store.checkinFromJson(JSONObject(json.toString()))
        assertTrue(again.isNote)
        assertFalse(again.isTask)
        assertEquals("n", store.checkinFromJson(store.checkinToJson(task)).seeNote)
        // A plain check-in says neither (older apps see nothing new).
        val plain = store.checkinToJson(checkin("c", "Daily"))
        assertFalse(plain.has("note"))
        assertFalse(plain.has("seeNote"))
        assertNull(store.checkinFromJson(plain).seeNote)
        // The tabs each belongs on.
        assertTrue(Store.onTab(rules, Store.TAB_NOTES))
        assertFalse(Store.onTab(rules, Store.TAB_CHECKINS))
        assertFalse(Store.onTab(checkin("c", "Daily"), Store.TAB_NOTES))
    }

    // ------------------------------------------------------------ tasks

    @Test
    fun backupsSayVersion5OnlyWithATask() {
        val backup = Backup(store, Comments(db, "", { "Alex" }, clock), BackupTest.FakeMedia(), BackupTest.FakeAlarms(), clock)
        store.checkins = listOf(checkin("daily", "Daily"))
        assertTrue(backup.export().contains("version: 4"))
        store.checkins = listOf(checkin("daily", "Daily"), task(date = LocalDate.of(2026, 12, 24)))
        val text = backup.export()
        assertTrue(text.contains("version: 5"))
        // And it comes back as a task, on its date.
        val c = backup.parse(text).checkins.single { it.name == "Call John" }
        assertTrue(c.isTask)
        assertEquals(Repeat.once(LocalDate.of(2026, 12, 24)), c.times.single().days)
    }

    @Test
    fun theFirstTasksCarryOver() {
        // Saved before tasks were a flag: the check-in repeated "once" on a date.
        val old = JSONObject(store.checkinToJson(checkin("t", "Call John")).toString())
            .put("repeat", JSONObject().put("kind", "once").put("days", JSONArray()).put("date", "2026-12-24"))
        val c = store.checkinFromJson(old)
        assertTrue(c.isTask)
        assertEquals(Repeat.EVERY_DAY, c.repeat)
        assertEquals(Repeat.once(LocalDate.of(2026, 12, 24)), c.times.single().days)
    }

    @Test
    fun goingIntoTheBacklogIsStamped() {
        val week = 7L * 24 * 60 * 60 * 1000
        val old = clock.now() - 2 * week
        store.checkins = listOf(
            task("new").copy(enabled = false),                       // new in the backlog: stamped now
            task("restored").copy(enabled = false, backlogAt = old), // its own time is kept
            task("active"),                                          // active: no stamp
        )
        assertNotNull(store.checkin("new")!!.backlogAt)
        assertEquals(old, store.checkin("restored")!!.backlogAt)
        assertNull(store.checkin("active")!!.backlogAt)
        assertEquals(1, store.tasksBackloggedSince(7))
        // Turning an active task off puts it in the backlog: stamped.
        store.updateCheckin("active") { it.copy(enabled = false) }
        assertNotNull(store.checkin("active")!!.backlogAt)
        assertEquals(2, store.tasksBackloggedSince(7))
        // Picking it (on again) still counts as added this week.
        store.updateCheckin("active") { it.copy(enabled = true) }
        assertEquals(2, store.tasksBackloggedSince(7))
    }

    // ------------------------------------------------------------ times with their own days

    @Test
    fun timesWithTheirOwnDaysAreSavedAndLoaded() {
        val c = checkin("t", "Wake").copy(times = listOf(
            AlarmTime(4, 0, Repeat.weekly(setOf(2))),
            AlarmTime(4, 45, Repeat.weekly(setOf(1, 3, 4, 5, 6, 7))),
            AlarmTime(21, 0),
        ))
        store.checkins = listOf(c)
        assertEquals(c, Store(db, "", clock).checkin("t"))
    }

    @Test
    fun changingATimeKeepsItsDays() {
        store.checkins = listOf(checkin("t", "Wake").copy(times = listOf(AlarmTime(4, 0, Repeat.weekly(setOf(2))))))
        store.updateCheckin("t") { it.copy(times = listOf(it.times[0].copy(hour = 3, minute = 50))) }
        assertEquals(Repeat.weekly(setOf(2)), store.checkin("t")!!.times[0].days)
        assertNull("other times inherit", AlarmTime(5, 0).days)
    }

    // ------------------------------------------------------------ soft results

    @Test
    fun softResultsStayOutOfTheStatsEvenAfterSwitchingToStrict() {
        val soda = Question("soda", "Soda?")
        store.checkins = listOf(checkin("s", "Soft one", listOf(soda)).copy(commitment = Checkin.SOFT))
        val days = Days.lastN(3)
        store.saveAnswers(days[0], "s", "12:00", mapOf("soda" to true)) // off track, but soft
        assertTrue(store.allResults("s").isEmpty())
        store.updateCheckin("s") { it.copy(commitment = Checkin.STRICT) }
        store.saveAnswers(days[1], "s", "12:00", mapOf("soda" to false)) // no soda: on track
        assertEquals("only the strict day counts", listOf(days[1]), store.allResults("s").keys.toList())
        assertEquals(1.0, Score.of(store.checkin("s")!!, store.allResults("s"))!!, 0.0)
        assertEquals(2, store.allResults("s", includeSoft = true).size)
    }

    // ------------------------------------------------------------ the library

    @Test
    fun theLibraryHasARunCheer() {
        val t = Library.TEMPLATES.first { it.key == "run-cheer" }
        assertTrue(t.checkin.voice)
        assertNotNull(t.checkin.events.singleOrNull { it.kind == Trigger.RUN_FOR && it.minRunMinutes == 30 })
    }

    @Test
    fun aCheckinsNoteIsOneOfYourNotes() {
        val rules = Library.note("n").copy(name = "Laundry rules")
        val wash = Library.task("t").copy(name = "Wash", seeNote = "n")
        store.checkins = listOf(wash, rules, checkin("c").copy(seeNote = "c"), Library.task("g").copy(seeNote = "gone"))
        val links: () -> Connections = { error("not asked for your own") }
        assertEquals("n", Notes.of(store, links, wash)!!.id)
        assertNull("not a note", Notes.of(store, links, store.checkin("c")!!))
        assertNull("gone", Notes.of(store, links, store.checkin("g")!!))
        assertNull("points to none", Notes.of(store, links, rules))
        assertEquals(listOf("n"), Notes.all(store).map { it.id })
    }

    @Test
    fun theNextRingSkipsTimesDoneEarlyOrSkipped() {
        val now = java.time.ZonedDateTime.of(2027, 1, 15, 8, 0, 0, 0, java.time.ZoneId.of("UTC"))
        val c = checkin("c").copy(times = listOf(AlarmTime(9, 0)))
        store.checkins = listOf(c)
        assertEquals("2027-01-15", AlarmPlan.upcoming(store, c, now)!!.day)
        store.markSkipped("2027-01-15", "c", "09:00")
        assertEquals("2027-01-16", AlarmPlan.upcoming(store, c, now)!!.day)
        assertNull("off", AlarmPlan.upcoming(store, c.copy(enabled = false), now))
        assertNull("no times", AlarmPlan.upcoming(store, c.copy(times = emptyList()), now))
    }
}

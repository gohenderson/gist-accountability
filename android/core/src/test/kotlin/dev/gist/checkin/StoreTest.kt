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
 * [Store] on a desktop SQLite: everything round-trips through the database, results go to
 * backups and devices as they always have, and the rules that depend on the time (backlog,
 * changes and deletions while syncing, settings between devices) hold. These ran on the
 * emulator before the core had its database.
 */
class StoreTest {
    private val clock = TestClock()
    private val db = GistDb(JdbcSql.open())
    private val store = Store(db, "", clock)

    /** A fresh read from the database, not the cache. */
    private fun reread(): Store {
        db.clearCaches()
        return Store(db, "", clock)
    }

    private val home = Place("Home", 40.7128, -74.006, 200)

    private fun everything() = Checkin(
        id = "all", name = "Everything", enabled = false, aboutYesterday = true,
        times = listOf(
            AlarmTime(6, 45),
            AlarmTime(9, 15, days = Repeat.once(LocalDate.of(2026, 12, 24))),
            AlarmTime(18, 0, days = Repeat.weekly(setOf(1, 3, 5)), where = Trigger.AT, place = home),
        ),
        repeat = Repeat.monthly(setOf(1, 15, 31, Repeat.LAST_DAY)),
        steps = listOf(
            StepConfig("m1", Steps.MATH, mathCount = 3, mathLevel = 4),
            StepConfig("s1", Steps.SCAN, scanCode = "ABC-123", scanLabel = "Sink"),
            StepConfig("q1", Steps.QUESTIONS, questions = listOf(
                Question("a", "A?", yesIsGood = true),
                Question("w", "Weight?", type = Question.NUMBER),
                Question("n", "Notes?", type = Question.TEXT),
            )),
            StepConfig("p1", Steps.PICK_TASKS, pickCount = 5),
            StepConfig("q2", Steps.QUESTIONS, questions = listOf(Question("a", "Same id, another step?"))),
            StepConfig("m2", Steps.MATH, mathCount = 10, mathLevel = 4), // the same kind again
        ),
        soundUri = "content://media/alarm/7", soundTitle = "Bells",
        background = Background(Background.SLIDESHOW, 5, "Keep going"),
        events = listOf(
            Trigger(Trigger.ARRIVE, place = home, windowStart = AlarmTime(7, 0), windowEnd = AlarmTime(22, 30),
                oncePerDay = false, days = Repeat.weekly(setOf(6, 7))),
            Trigger(Trigger.RUN_FOR, minRunMinutes = 30),
            Trigger(Trigger.LEAVE, place = Place("Gym", -33.9, 151.2, 1000)),
        ),
        category = "Health", commitment = Checkin.VOICE, snoozeMinutes = 20,
        voiceSource = Checkin.VOICE_CLIP, voiceText = "Halfway!", voiceHeadphonesOnly = false,
        task = true, doneAt = 1_700_000_000_000, backlogAt = 1_690_000_000_000,
        description = "Line one\nLine two", timeCommitment = "hours", followsUp = "earlier",
        sharedWith = setOf("link1", "link2"), assignee = "link1", doneBy = "Jess",
        linkedFrom = "link9/theirs", linkedAssignee = Store.LINK_YOU, linkedGone = true, linkedDoneAt = 1_695_000_000_000,
        updatedAt = 1_700_000_000_123,
    )

    private fun plain(id: String) = Checkin(id, id)

    // ------------------------------------------------------------ check-ins

    @Test
    fun aFreshInstallStartsWithMorningAndEvening() {
        assertEquals(listOf("morning", "evening"), store.checkins.map { it.id })
        assertEquals(Store.DEFAULT_CHECKINS, reread().checkins)
    }

    @Test
    fun everyCheckinFieldRoundTrips() {
        val list = listOf(
            everything(),
            plain("plain"),
            everything().copy(id = "silent", soundUri = Checkin.SILENT, task = false, doneAt = null),
            everything().copy(id = "quiet", soundUri = Checkin.QUIET, sharedWith = emptySet(), linkedFrom = null),
            everything().copy(id = "default-sound", soundUri = null, times = emptyList(), events = emptyList(), steps = emptyList()),
            plain("note").copy(note = true, task = false, times = emptyList()),
            plain("pointing").copy(seeNote = "note"),
        )
        store.checkins = list
        assertEquals(list, reread().checkins)
        // And as JSON (backups and your devices).
        listOf(everything(), plain("plain"), list[5], list[6]).forEach { assertEquals(it, Store.parseCheckin(Store.checkinJson(it))) }
    }

    @Test
    fun anEmptyListIsNotTheExamples() {
        store.checkins = emptyList()
        assertTrue(reread().checkins.isEmpty())
        store.wipe()
        assertEquals("never saved: the examples", Store.DEFAULT_CHECKINS, reread().checkins)
    }

    @Test
    fun repeatRulesRoundTrip() {
        for (r in listOf(Repeat.EVERY_DAY, Repeat.weekly(setOf(1, 3, 5)), Repeat.monthly(setOf(1, Repeat.LAST_DAY)), Repeat.once(LocalDate.of(2026, 12, 24)))) {
            assertEquals(r, Repeat.fromJson(r.toJson()))
        }
        assertEquals(Repeat.EVERY_DAY, Repeat.fromJson(null))
    }

    @Test
    fun aCheckinSavedBeforeStepsCouldRepeatKeepsItsSteps() {
        // The older layout: one math / scan / questions setup on the check-in plus an order of kinds.
        val c = Store.parseCheckin(JSONObject("""{"id":"old","name":"Old","times":["07:00"],"mathCount":4,"mathLevel":2,
            "scanCode":"CODE","scanLabel":"Sink","questions":[{"id":"a","text":"A?","yesIsGood":true}],
            "steps":["questions","math"]}"""))
        assertEquals(listOf(Steps.QUESTIONS, Steps.MATH, Steps.SCAN), c.steps.map { it.kind })
        assertEquals(4, c.steps[1].mathCount)
        assertEquals("CODE", c.steps[2].scanCode)
        assertEquals(listOf("a"), c.questions.map { it.id })
    }

    @Test
    fun aTaskGoingIntoTheBacklogIsStampedWithWhen() {
        store.checkins = listOf(plain("t").copy(task = true))
        assertNull(store.checkin("t")!!.backlogAt)
        clock.advance(60_000)
        store.updateCheckin("t") { it.copy(enabled = false) }
        assertEquals(clock.ms, reread().checkin("t")!!.backlogAt)
        assertEquals(1, store.tasksBackloggedSince(1))
        // A time set by the caller (a restored backup) is kept.
        store.checkins = listOf(plain("u").copy(task = true, enabled = false, backlogAt = 5))
        assertEquals(5L, reread().checkin("u")!!.backlogAt)
    }

    @Test
    fun whileSyncingChangesAreStampedAndDeletionsRemembered() {
        store.checkins = listOf(plain("a"), plain("b"))
        assertNull("not syncing: no stamps", store.checkin("a")!!.updatedAt)
        store.tracking = true
        clock.advance(1_000)
        store.updateCheckin("a") { it.copy(name = "Renamed") }
        assertEquals(clock.ms, reread().checkin("a")!!.updatedAt)
        assertNull("unchanged: unstamped", store.checkin("b")!!.updatedAt)
        // From another device, with its own time: kept as it is.
        store.updateCheckin("b") { it.copy(name = "From there", updatedAt = 42) }
        assertEquals(42L, reread().checkin("b")!!.updatedAt)

        clock.advance(1_000)
        store.checkins = store.checkins.filter { it.id != "b" }
        assertEquals(mapOf("b" to clock.ms), reread().deleted)
        // Reordering (not just adding or deleting) stamps the order.
        store.checkins = store.checkins + plain("c")
        assertEquals(0L, store.orderAt)
        clock.advance(1_000)
        store.reorder(listOf("c", "a"))
        assertEquals(listOf("c", "a"), reread().checkins.map { it.id })
        assertEquals(clock.ms, store.orderAt)
    }

    @Test
    fun deletingACheckinDeletesItsComments() {
        store.checkins = listOf(plain("a"), plain("b"))
        db.tx { w ->
            listOf("a", "b").forEach { t ->
                w.insert("comment", mapOf("profile_id" to "", "id" to "k-$t", "thread" to t, "text" to "Hi", "mine" to 1,
                    "created_at" to 1, "updated_at" to 1, "got_at" to 1))
            }
        }
        store.checkins = listOf(plain("b"))
        assertEquals(listOf("b"), db.sql.query("SELECT thread FROM comment").map { it.str("thread") })
    }

    @Test
    fun followUpsAndCompletingTasks() {
        store.checkins = listOf(plain("t").copy(task = true, category = "Home", steps = listOf(StepConfig("s", Steps.MATH, mathCount = 2))), plain("z"))
        val f = store.createFollowUp("t", active = false, newId = "f")!!
        assertEquals("(Follow-Up) t", f.name)
        assertEquals(listOf("t", "f", "z"), store.checkins.map { it.id })
        assertEquals("t", f.followsUp)
        assertTrue(f.times.isEmpty())
        assertEquals("Home", f.category)
        assertTrue("fresh step ids", f.steps.single().id != "s")
        assertEquals("one prefix only", "(Follow-Up) t", store.followUpName(f.name))
        assertEquals(listOf("f"), store.followUpsOf("t").map { it.id })

        // Doing a task once completes it, and takes it off the waiting list.
        store.pending = listOf(Pending("t", "2026-11-07", "09:00"), Pending("t", "2026-11-07", "09:00", practice = true))
        clock.advance(5_000)
        store.markDone("2026-11-07", "t", "09:00")
        val t = reread().checkin("t")!!
        assertEquals(clock.ms, t.doneAt)
        assertFalse(t.enabled)
        assertEquals(listOf(Pending("t", "2026-11-07", "09:00", practice = true)), store.pending)
        assertEquals(1, store.tasksDoneSince(1))
        store.reopenTask("t")
        assertNull(reread().checkin("t")!!.doneAt)
        assertTrue(store.checkin("t")!!.enabled)
    }

    // ------------------------------------------------------------ results

    @Test
    fun resultsRoundTripAsTheyGoToBackupsAndDevices() {
        store.checkins = listOf(plain("c"))
        val history = JSONObject("""{
            "2026-11-01": {"12:00": {"s": "answered", "a": {"a": true, "b": false}, "v": {"w": 182.4, "n": "felt good", "e": ""},
                                     "early": true, "w": 1762000000000, "took": {"start": 12, "steps": 40}, "future": {"x": [1, 2]}}},
            "2026-11-02": {"12:00": {"s": "rang", "a": {}, "early": false, "rangAt": 1762100000000},
                           "": {"s": "done", "a": {}, "early": false, "soft": true, "took": {"steps": 5}}}
        }""")
        store.putHistory("c", history, merge = false)
        assertEquals(norm(history), norm(reread().historyJson("c")))
        val r = store.result("2026-11-01", "c", "12:00")!!
        assertEquals(mapOf("a" to true, "b" to false), r.answers)
        assertEquals(mapOf("w" to "182.4", "n" to "felt good", "e" to ""), r.values)
        assertEquals(Took(12, 40), r.took)
        assertEquals(mapOf("a" to true, "b" to false), store.entry("2026-11-01"))
        // "Rang" is a result; the soft one isn't counted.
        assertEquals(setOf("12:00"), store.allResults("c")["2026-11-02"]!!.keys)
        assertEquals(setOf("12:00", ""), store.allResults("c", includeSoft = true)["2026-11-02"]!!.keys)
        // Everything, as a backup has it: day → check-in → time.
        val all = store.entriesJson()
        history.keys().forEach { day -> assertEquals(norm(history.getJSONObject(day)), norm(all.getJSONObject(day).getJSONObject("c"))) }
        store.clearResult("2026-11-01", "c", "12:00")
        assertNull(store.result("2026-11-01", "c", "12:00"))
        store.deleteHistory("c")
        assertEquals(0, store.historyJson("c").length())
    }

    @Test
    fun eachTimeKeepsItsOwnResult() {
        store.saveAnswers("2026-11-07", "eve", "07:00", mapOf("soda" to false))
        store.saveAnswers("2026-11-07", "eve", "21:30", mapOf("soda" to true))
        store.saveAnswers("2026-11-07", "other", "07:00", mapOf("latefood" to true)) // another check-in, same time
        assertEquals(mapOf("soda" to false), store.result("2026-11-07", "eve", "07:00")!!.answers)
        assertEquals(mapOf("soda" to true), store.result("2026-11-07", "eve", "21:30")!!.answers)
        assertEquals(mapOf("latefood" to true), store.result("2026-11-07", "other", "07:00")!!.answers)
        store.saveAnswers("2026-11-07", "eve", "21:30", mapOf("soda" to false)) // fixing overwrites only that time
        assertEquals(mapOf("soda" to false), store.result("2026-11-07", "eve", "21:30")!!.answers)
        // Answers merge into what's saved; an empty value replaces one saved before.
        store.saveAnswers("2026-11-07", "eve", "21:30", mapOf("veg" to true), values = mapOf("w" to "180"))
        store.saveAnswers("2026-11-07", "eve", "21:30", emptyMap(), values = mapOf("w" to ""))
        val r = store.result("2026-11-07", "eve", "21:30")!!
        assertEquals(mapOf("soda" to false, "veg" to true), r.answers)
        assertEquals(mapOf("w" to ""), r.values)
    }

    @Test
    fun ringingDoesntOverwriteAFinishedOrSkippedTime() {
        store.markSkipped("2026-11-07", "t", "22:15")
        store.markRang("2026-11-07", "t", "22:15")
        assertEquals(SlotResult.SKIPPED, store.result("2026-11-07", "t", "22:15")!!.status)
        assertTrue(store.isClosed("2026-11-07", "t", "22:15"))

        store.markRang("2026-11-07", "t", "07:30")
        val rang = store.result("2026-11-07", "t", "07:30")!!
        assertEquals(SlotResult.RANG, rang.status)
        assertEquals(clock.ms, rang.rangAt)
        assertFalse("rang but unfinished isn't closed", store.isClosed("2026-11-07", "t", "07:30"))

        store.clearResult("2026-11-07", "t", "22:15")
        assertNull(store.result("2026-11-07", "t", "22:15"))
    }

    @Test
    fun resultsWhileACheckinIsntStrictAreSoft() {
        store.checkins = listOf(plain("s").copy(commitment = Checkin.SOFT))
        store.markDone("2026-11-07", "s", "09:00")
        assertTrue(store.result("2026-11-07", "s", "09:00")!!.soft)
        assertTrue("no stats while it isn't strict", store.allResults("s").isEmpty())
    }

    @Test
    fun whileSyncingResultsCarryWhenTheyChanged() {
        store.markDone("2026-11-07", "c", "09:00")
        assertFalse(store.slotJson("2026-11-07", "c", "09:00")!!.has("w"))
        store.tracking = true
        clock.advance(1_000)
        store.markDone("2026-11-07", "c", "09:00")
        assertEquals(clock.ms, store.slotJson("2026-11-07", "c", "09:00")!!.getLong("w"))
        // Written as they came from another device.
        store.putSlotsJson(listOf(Pending("c", "2026-11-08", "09:00") to JSONObject("""{"s":"skipped","a":{},"early":false,"w":7}""")))
        assertEquals(SlotResult.SKIPPED, store.result("2026-11-08", "c", "09:00")!!.status)
        assertEquals(7L, store.slotJson("2026-11-08", "c", "09:00")!!.getLong("w"))
    }

    // ------------------------------------------------------------ the waiting list

    @Test
    fun theWaitingListKeepsItsOrder() {
        store.checkins = listOf(plain("a"), plain("b"))
        val list = listOf(Pending("b", "2026-11-02", "12:00"), Pending("a", "2026-11-01", "12:00"), Pending("a", "2026-11-01", "12:00", practice = true))
        store.pending = list
        assertEquals(list, reread().pending)
        store.removePending(list[0])
        assertEquals(list.drop(1), reread().pending)
        store.addPending(list[1]) // already there
        assertEquals(list.drop(1), store.pending)
        store.checkins = listOf(plain("b"))
        store.prunePending()
        assertTrue("a was deleted", store.pending.isEmpty())
    }

    @Test
    fun quietCheckinsAndThisDeviceNotRingingWaitWithoutTheAlarm() {
        store.checkins = listOf(plain("q").copy(soundUri = Checkin.QUIET), plain("r"))
        store.pending = listOf(Pending("q", "2026-11-07", "09:00"), Pending("r", "2026-11-07", "09:00"), Pending("q", "2026-11-07", "10:00", practice = true))
        assertEquals(listOf("r", "q"), store.alarmPending.map { it.checkinId })
        store.ringHere = false
        assertEquals("only a practice still rings", listOf(Pending("q", "2026-11-07", "10:00", practice = true)), store.alarmPending)
    }

    // ------------------------------------------------------------ settings

    @Test
    fun settingsAndTheirDefaults() {
        assertEquals(Store.THEME_SYSTEM, store.theme)
        assertEquals(Store.DEFAULT_PAUSE, store.pauseSeconds)
        assertEquals(Store.QUICK_DEFAULT, store.quickMinutes)
        assertEquals(Store.TAB_TASKS, store.startTab)
        assertEquals(Grouping.SORT_CUSTOM, store.sort)
        store.theme = Store.THEME_DARK
        store.pauseSeconds = 7 // not a choice: the default
        store.quickMinutes = 90
        store.startTab = Store.TAB_NOTES
        store.view = Grouping.BY_CATEGORY
        store.collapsed = setOf("x", "y")
        store.groupOrder = listOf("b", "a")
        store.expandedCheckin = "c"
        val s = reread()
        assertEquals(Store.THEME_DARK, s.theme)
        assertEquals(Store.DEFAULT_PAUSE, s.pauseSeconds)
        assertEquals(90, s.quickMinutes)
        assertEquals(Grouping.BY_CATEGORY, s.viewFor(Store.TAB_NOTES))
        assertEquals("each tab has its own view", Grouping.UNGROUPED, s.viewFor(Store.TAB_TASKS))
        assertEquals(setOf("x", "y"), s.collapsed)
        assertEquals(listOf("b", "a"), s.groupOrder)
        assertEquals("c", s.expandedCheckin)
    }

    @Test
    fun sharedSettingsTravelBetweenDevicesAndTheLaterChangeWins() {
        store.theme = Store.THEME_DARK
        assertTrue("not syncing: nothing to send", store.syncedSettings().isEmpty())
        store.tracking = true
        clock.advance(1_000)
        store.collapsed = setOf("b", "a")
        store.startTab = Store.TAB_NOTES // this device's own: not shared
        assertEquals(mapOf("collapsedGroups" to ("""["a","b"]""" to clock.ms)), store.syncedSettings())

        // Joining devices take what was set before syncing started.
        clock.advance(1_000)
        store.stampForSync()
        assertEquals(clock.ms, store.syncedSettings()["theme"]!!.second)
        assertEquals(clock.ms, store.orderAt)

        // From another device: taken only if it changed there later.
        assertFalse(store.takeSetting("theme", Store.THEME_LIGHT.toString(), clock.ms - 1))
        assertEquals(Store.THEME_DARK, store.theme)
        assertTrue(store.takeSetting("theme", Store.THEME_LIGHT.toString(), clock.ms + 1))
        assertEquals(Store.THEME_LIGHT, reread().theme)
        assertTrue(store.takeSetting("linkName", "\"Greg\"", clock.ms + 1))
        assertEquals("Greg", store.linkName)
        assertTrue(store.takeSetting("collapsedGroups", """["z"]""", clock.ms + 1))
        assertEquals(setOf("z"), store.collapsed)
        assertFalse("not a shared setting", store.takeSetting("ringHere", "false", clock.ms + 1))
        assertFalse("can't be read", store.takeSetting("pauseSeconds", "\"soon\"", clock.ms + 2))
    }

    @Test
    fun profilesKeepTheirOwn() {
        db.tx { it.insert("profile", mapOf("id" to "work", "name" to "Work", "position" to 1)) }
        val work = Store(db, "work", clock)
        work.checkins = listOf(plain("w"))
        work.theme = Store.THEME_LIGHT
        work.markDone("2026-11-07", "w", "09:00")
        assertEquals(Store.DEFAULT_CHECKINS, store.checkins)
        assertEquals(Store.THEME_SYSTEM, store.theme)
        assertNull(store.result("2026-11-07", "w", "09:00"))
        assertNotNull(work.result("2026-11-07", "w", "09:00"))
    }

    /** JSON as sorted maps and lists, to compare by content. */
    private fun norm(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().toList().sorted().associateWith { norm(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { norm(v.get(it)) }
        is Number -> java.math.BigDecimal(v.toString()).stripTrailingZeros()
        else -> v
    }
}

package dev.gist.checkin

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * Updating from the preferences files keeps everything. (The database itself, round trips and
 * settings are tested on the JVM: core's GistDbTest and StoreTest.)
 */
@RunWith(AndroidJUnit4::class)
class DatabaseTest {
    private val ctx get() = TestEnv.ctx

    @After
    fun tearDown() {
        Profiles.setCurrent(ctx, Profiles.DEFAULT)
        Profiles.rename(ctx, Profiles.DEFAULT, Profiles.DEFAULT_NAME)
        Profiles.prefs(ctx, Connections.PREFS).edit().clear().commit()
        TestEnv.reset(emptyList())
        listOf("gist", "gist-links", "gist-profiles", "gist@work1", "gist-links@work1").forEach { ctx.deleteSharedPreferences(it) }
    }

    /** A fresh read from the database, not the cache. */
    private fun reread(c: Context = ctx): Store {
        Db.get(ctx).clearCaches()
        return Store(c)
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

    @Test
    fun anUpdateFromThePreferencesFilesKeepsEverything() {
        TestEnv.reset(emptyList())
        val mine = JSONArray().put(Store.checkinJson(everything())).put(Store.checkinJson(TestEnv.checkin("plain")))
        val results = """{"2026-11-01": {"all": {"07:00": {"s": "answered", "a": {"a": true}, "v": {"w": 80}, "early": false}}}}"""
        val pending = """[{"c": "plain", "d": "2026-11-02", "t": "12:00", "p": false}]"""
        ctx.getSharedPreferences("gist-profiles", Context.MODE_PRIVATE).edit()
            .putString("profiles", """[{"id": "", "name": "Home life"}, {"id": "work1", "name": "Work"}]""")
            .putString("current", "work1")
            .commit()
        ctx.getSharedPreferences("gist@work1", Context.MODE_PRIVATE).edit()
            .putString("checkins", JSONArray().put(Store.checkinJson(TestEnv.checkin("job"))).toString())
            .putInt("pauseSeconds", 15)
            .commit()
        ctx.getSharedPreferences("gist-links@work1", Context.MODE_PRIVATE).edit().putString("myName", "Greg at work").commit()
        ctx.getSharedPreferences("gist-links", Context.MODE_PRIVATE).edit().putString("links", "[]").putString("myName", "Greg").commit()
        TestEnv.importLegacy("gist", mapOf(
            "checkins" to mine.toString(), "results" to results, "pendingList" to pending,
            "deleted" to """{"gone": 1700000000000}""", "theme" to Store.THEME_DARK, "collapsedGroups" to setOf("c:Health", "c:"),
            "orderAt" to 1_700_000_000_999L, "ringHere" to false,
        ))

        val s = reread()
        assertEquals(listOf(everything(), TestEnv.checkin("plain")), s.checkins)
        assertEquals(true, s.result("2026-11-01", "all", "07:00")!!.answers["a"])
        assertEquals("80", s.result("2026-11-01", "all", "07:00")!!.values["w"])
        assertEquals(listOf(Pending("plain", "2026-11-02", "12:00")), s.pending)
        assertEquals(mapOf("gone" to 1_700_000_000_000L), s.deleted)
        assertEquals(Store.THEME_DARK, s.theme)
        assertEquals(setOf("c:Health", "c:"), s.collapsed)
        assertEquals(1_700_000_000_999L, s.orderAt)
        assertFalse(s.ringHere)
        assertEquals("Greg", Profiles.prefs(ctx, Connections.PREFS).getString("myName", null))
        assertEquals("[]", Profiles.prefs(ctx, Connections.PREFS).getString("links", null))
        // The other profile, its name, and that it was the one you were on
        assertEquals(listOf("Home life", "Work"), Profiles.all(ctx).map { it.name })
        assertEquals("work1", Profiles.current(ctx))
        val work = Profiles.scoped(ctx, "work1")
        assertEquals(listOf("job"), reread(work).checkins.map { it.id })
        assertEquals(15, Store(work).pauseSeconds)
        assertEquals("Greg at work", Profiles.prefs(work, Connections.PREFS).getString("myName", null))
        // And the old files are gone
        val dir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        listOf("gist", "gist-links", "gist-profiles", "gist@work1", "gist-links@work1").forEach {
            assertFalse("$it.xml deleted", File(dir, "$it.xml").exists())
        }
    }

    @Test
    fun aPartThatCantBeReadIsLeftInItsFile() {
        TestEnv.reset(emptyList())
        TestEnv.importLegacy("gist", mapOf(
            "checkins" to JSONArray().put(Store.checkinJson(TestEnv.checkin("kept"))).toString(),
            "results" to "{ not json",
        ))
        assertEquals(listOf("kept"), reread().checkins.map { it.id })
        assertTrue("the file stays for a later version to try again",
            File(File(ctx.applicationInfo.dataDir, "shared_prefs"), "gist.xml").exists())
    }

    /** JSON as sorted maps and lists, to compare by content. */
    private fun norm(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().toList().sorted().associateWith { norm(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { norm(v.get(it)) }
        is Number -> java.math.BigDecimal(v.toString()).stripTrailingZeros()
        else -> v
    }
}

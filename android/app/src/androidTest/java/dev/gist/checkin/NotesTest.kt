package dev.gist.checkin

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Notes: the Notes tab, a note's page (details only), and a check-in pointing to one. */
@RunWith(AndroidJUnit4::class)
class NotesTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    @Before
    fun setUp() {
        TestEnv.shell("pm grant ${TestEnv.ctx.packageName} android.permission.POST_NOTIFICATIONS")
        TestEnv.allowOverlay(true)
    }

    @After
    fun tearDown() {
        TestEnv.allowOverlay(false)
        TestEnv.store.expandedCheckin = null
        TestEnv.reset(emptyList())
    }

    private fun main() = ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java))

    private fun note(id: String, name: String, text: String) =
        Library.note(id).copy(name = name, description = text)

    @Test
    fun theNotesTabIsLastAndPlusMakesANoteThatOnlyHasDetails() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        main().use { s ->
            s.onActivity { a ->
                val x = listOf("tasks", "backlog", "checkins", "notes").map { k ->
                    IntArray(2).also { a.window.decorView.findViewWithTag<android.view.View>("tab:$k").getLocationOnScreen(it) }[0]
                }
                assertEquals("Tasks, Backlog, Check-ins, Notes", x.sorted(), x)
            }
            onView(tagged("tab:notes")).perform(click())
            onView(tagged("notes-count")).check(matches(withText("0")))
            onView(tagged("card:c")).check(doesNotExist())
            onView(tagged("add")).perform(click())
            // Its page: details only (no schedule, steps or alarm).
            TestEnv.eventually { onView(tagged("checkin-name")).check(matches(isDisplayed())) }
            onView(tagged("add-trigger")).check(doesNotExist())
            onView(tagged("task-switch")).check(doesNotExist())
            onView(tagged("time-commitment")).check(doesNotExist())
            onView(tagged("see-note")).check(doesNotExist())
            onView(tagged("checkin-name")).perform(replaceText("Laundry rules"))
            onView(tagged("checkin-description")).perform(scrollTo(), replaceText("- Low heat\n- One dryer sheet"), closeSoftKeyboard())
            pressBack()
        }
        val n = TestEnv.store.checkins.single { it.isNote }
        assertEquals("Laundry rules", n.name)
        assertEquals("- Low heat\n- One dryer sheet", n.description)
        assertFalse("never rings", n.enabled)
        assertTrue(AlarmScheduler.occurrences(n).isEmpty())
        // On the Notes tab only, its first line under its name.
        TestEnv.store.startTab = Store.TAB_NOTES
        main().use {
            onView(tagged("row:${n.id}")).check(matches(isDisplayed()))
            onView(tagged("next-line:${n.id}")).check(matches(withText("- Low heat")))
            onView(tagged("marker:${n.id}")).check(doesNotExist())
            onView(tagged("tab:checkins")).perform(click())
            onView(tagged("row:${n.id}")).check(doesNotExist())
            onView(tagged("card:c")).check(doesNotExist())
            onView(tagged("row:c")).check(matches(isDisplayed()))
        }
    }

    @Test
    fun aTaskPointsToANoteAndItsCardOpensIt() {
        val rules = note("n", "Laundry rules", "- Low heat\n- One dryer sheet")
        val task = Library.task("t").copy(name = "Wash Sydney's clothes", enabled = true)
        TestEnv.reset(listOf(task, rules))
        // Pick its note on its page.
        ActivityScenario.launch<CheckinEditActivity>(CheckinEditActivity.intent(TestEnv.ctx, "t")).use {
            onView(tagged("see-note")).perform(scrollTo()).check(matches(withText("Note: none")))
            onView(tagged("see-note")).perform(click())
            onView(tagged("note:n")).inRoot(isDialog()).perform(click())
            TestEnv.eventually { onView(tagged("see-note")).perform(scrollTo()).check(matches(withText("Note: Laundry rules"))) }
        }
        assertEquals("n", TestEnv.store.checkin("t")!!.seeNote)
        // Its card: See: Laundry rules, opening the note (yours, so it can be edited from there).
        TestEnv.store.startTab = Store.TAB_TASKS
        TestEnv.store.expandedCheckin = "t"
        main().use {
            onView(tagged("see-note:t")).perform(scrollTo()).check(matches(withText("📄 See: Laundry rules")))
            onView(tagged("see-note:t")).perform(click())
            TestEnv.eventually { onView(tagged("description-text")).check(matches(withText("- Low heat\n- One dryer sheet"))) }
            onView(tagged("description-title")).check(matches(withText("Laundry rules")))
            onView(tagged("description-edit")).check(matches(isDisplayed()))
            onView(tagged("description-close")).perform(click())
        }
        // The note gone: no link.
        TestEnv.store.checkins = TestEnv.store.checkins.filter { it.id != "n" }
        TestEnv.store.startTab = Store.TAB_TASKS
        TestEnv.store.expandedCheckin = "t"
        main().use {
            TestEnv.eventually { onView(tagged("card:t")).check(matches(isDisplayed())) }
            onView(tagged("see-note:t")).check(doesNotExist())
        }
    }

    @Test
    fun notesAndTheirLinksAreKeptAndSynced() {
        val rules = note("n", "Laundry rules", "Low heat")
        val task = Library.task("t").copy(name = "Wash", seeNote = "n")
        TestEnv.reset(listOf(task, rules))
        // The database.
        val back = Store(TestEnv.ctx).checkins
        assertTrue(back.single { it.id == "n" }.isNote)
        assertEquals("n", back.single { it.id == "t" }.seeNote)
        // What goes to your devices, people and backups.
        val json = TestEnv.store.checkinToJson(rules)
        assertTrue(json.getBoolean("note"))
        val again = TestEnv.store.checkinFromJson(JSONObject(json.toString()))
        assertTrue(again.isNote)
        assertFalse(again.isTask)
        assertEquals("n", TestEnv.store.checkinFromJson(TestEnv.store.checkinToJson(task)).seeNote)
        // A plain check-in says neither (older apps see nothing new).
        val plain = TestEnv.store.checkinToJson(TestEnv.checkin("c", "Daily"))
        assertFalse(plain.has("note"))
        assertFalse(plain.has("seeNote"))
        assertNull(TestEnv.store.checkinFromJson(plain).seeNote)
        // The tabs each belongs on.
        assertTrue(Store.onTab(rules, Store.TAB_NOTES))
        assertFalse(Store.onTab(rules, Store.TAB_CHECKINS))
        assertFalse(Store.onTab(TestEnv.checkin("c", "Daily"), Store.TAB_NOTES))
    }
}

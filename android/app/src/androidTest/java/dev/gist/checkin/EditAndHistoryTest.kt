package dev.gist.checkin

import android.app.AlarmManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withHint
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.containsString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** A check-in's edit page: changes persist and the alarm follows. */
@RunWith(AndroidJUnit4::class)
class EditCheckinTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private val first = Question("first", "First question?")
    private val second = Question("second", "Second question?")

    private fun open(id: String): ActivityScenario<CheckinEditActivity> =
        ActivityScenario.launch(CheckinEditActivity.intent(TestEnv.ctx, id))

    private fun questionsPage(id: String): ActivityScenario<StepEditActivity> =
        ActivityScenario.launch(StepEditActivity.intent(TestEnv.ctx, id, "q"))

    @After
    fun tearDown() = TestEnv.reset(emptyList())

    @Test
    fun renameSavesAsYouType() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Morning")))
        open("c").use {
            onView(tagged("checkin-name")).perform(replaceText("Starting the Day"), closeSoftKeyboard())
        }
        assertEquals("Starting the Day", TestEnv.store.checkin("c")!!.name)
    }

    @Test
    fun addQuestionThroughTheDialog() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Evening", listOf(first))))
        questionsPage("c").use {
            onView(withText("+ Add question")).perform(scrollTo(), click())
            onView(withHint("e.g. Did you drink alcohol today?")).inRoot(isDialog())
                .perform(replaceText("Did you walk today?"))
            onView(withText("Answering \"Yes\" is on track")).inRoot(isDialog()).perform(click())
            onView(withText("Save")).inRoot(isDialog()).perform(click())
            onView(withText(containsString("Did you walk today?"))).perform(scrollTo()).check(matches(isDisplayed()))
        }
        val qs = TestEnv.store.checkin("c")!!.questions
        assertEquals(listOf("First question?", "Did you walk today?"), qs.map { it.text })
        assertTrue("new question should be on track when answered Yes", qs[1].yesIsGood)
    }

    @Test
    fun moveQuestionUp() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Evening", listOf(first, second))))
        questionsPage("c").use {
            onView(withText("↑")).perform(scrollTo(), click())
        }
        assertEquals(listOf("second", "first"), TestEnv.store.checkin("c")!!.questions.map { it.id })
    }

    @Test
    fun turningTheAlarmOffAndOnCancelsAndReschedulesTheAlarm() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Noon")))
        AlarmScheduler.schedule(TestEnv.ctx, TestEnv.store.checkin("c")!!)
        val am = TestEnv.ctx.getSystemService(AlarmManager::class.java)
        assertNotNull("alarm should be scheduled to start with", am.nextAlarmClock)

        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(withText("Alarm on")).perform(scrollTo(), click())
            assertFalse(TestEnv.store.checkin("c")!!.enabled)
            assertNull("alarm should be cancelled", am.nextAlarmClock)

            onView(withText("Alarm on")).perform(scrollTo(), click())
            assertTrue(TestEnv.store.checkin("c")!!.enabled)
            val next = am.nextAlarmClock
            assertNotNull("alarm should be back", next)
            assertEquals(AlarmScheduler.nextTriggerMillis(12, 0) / 1000, next!!.triggerTime / 1000)
        }
    }

    @Test
    fun removingATimeReschedulesForTheRemainingOnes() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Teeth").copy(times = listOf(AlarmTime(7, 0), AlarmTime(22, 0)))))
        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(tagged("trigger-remove:0")).perform(scrollTo(), click())
        }
        val c = TestEnv.store.checkin("c")!!
        assertEquals(listOf(AlarmTime(22, 0)), c.times)
        val am = TestEnv.ctx.getSystemService(AlarmManager::class.java)
        assertEquals(AlarmScheduler.nextTriggerMillis(22, 0) / 1000, am.nextAlarmClock!!.triggerTime / 1000)
    }

    @Test
    fun choosingWeekdaysSavesTheRuleAndMovesTheAlarm() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Work")))
        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(tagged("trigger-days:0")).perform(scrollTo(), click())
            onView(withText("Weekdays (Mon–Fri)")).inRoot(isDialog()).perform(click())
            onView(tagged("trigger-days:0")).perform(scrollTo()).check(matches(withText("Mon–Fri")))
        }
        val c = TestEnv.store.checkin("c")!!
        assertEquals(Repeat.weekly(Repeat.WEEKDAYS), c.daysFor(c.times.single()))
        val am = TestEnv.ctx.getSystemService(AlarmManager::class.java)
        assertEquals(AlarmScheduler.nextTriggerMillis(c)!! / 1000, am.nextAlarmClock!!.triggerTime / 1000)
    }

    @Test
    fun monthlyOnTheFirstThroughTheDateList() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Bills")))
        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(tagged("trigger-days:0")).perform(scrollTo(), click())
            onView(withText("Monthly on certain dates…")).inRoot(isDialog()).perform(click())
            onView(withText("1st")).inRoot(isDialog()).perform(click())
            onView(withText("Save")).inRoot(isDialog()).perform(click())
            onView(tagged("trigger-days:0")).perform(scrollTo()).check(matches(withText("monthly on the 1st")))
        }
        val c = TestEnv.store.checkin("c")!!
        assertEquals(Repeat.monthly(setOf(1)), c.daysFor(c.times.single()))
        val next = java.time.Instant.ofEpochMilli(
            TestEnv.ctx.getSystemService(AlarmManager::class.java).nextAlarmClock!!.triggerTime,
        ).atZone(java.time.ZoneId.systemDefault())
        assertEquals(1, next.dayOfMonth)
    }

    @Test
    fun removingTheLastTriggerLeavesItSilentAndSaysSo() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Single")))
        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(tagged("trigger-remove:0")).perform(scrollTo(), click())
            onView(withText("No triggers: it never rings on its own. Add one below.")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("trigger:0")).check(doesNotExist())
        }
        assertTrue(TestEnv.store.checkin("c")!!.hasNoTriggers)
        assertEquals("no alarm left", null, TestEnv.ctx.getSystemService(AlarmManager::class.java).nextAlarmClock)
    }

    @Test
    fun addTriggerThenMakeItAnArrival() {
        for (p in listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION")) {
            TestEnv.shell("pm grant ${TestEnv.ctx.packageName} android.permission.$p")
        }
        TestEnv.reset(listOf(TestEnv.checkin("c", "Mixed")))
        open("c").use {
            TestEnv.openSection(CheckinEditActivity.SECTION_SCHEDULE)
            onView(tagged("add-trigger")).perform(scrollTo(), click())
            onView(tagged("trigger:1")).perform(scrollTo()).check(matches(isDisplayed()))
            // Trigger 2 becomes "when I leave", at an existing coordinate.
            onView(tagged("trigger-when:1")).perform(scrollTo(), click())
            onView(tagged("kind:leave")).inRoot(isDialog()).perform(click())
            onView(withText("Enter coordinates…")).inRoot(isDialog()).perform(click())
            onView(tagged("place-coords")).inRoot(isDialog()).perform(replaceText("40.7128, -74.0060"))
            onView(withText("Next")).inRoot(isDialog()).perform(click())
            onView(tagged("place-name")).inRoot(isDialog()).perform(replaceText("Home"))
            onView(withText("Save")).inRoot(isDialog()).perform(click())
            onView(tagged("trigger-place:1")).perform(scrollTo()).check(matches(withText("Home · 200 m")))
            onView(tagged("trigger-time:1")).perform(scrollTo()).check(matches(withText("Anytime")))
        }
        val c = TestEnv.store.checkin("c")!!
        assertEquals(listOf(AlarmTime(12, 0)), c.times)
        assertEquals(Trigger.LEAVE, c.events.single().kind)
        assertEquals("Home", c.events.single().place!!.name)
    }

    @Test
    fun descriptionAndTimeCommitmentAreSaved() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Call John")))
        open("c").use {
            onView(tagged("checkin-description")).perform(scrollTo(), replaceText("Ask about the boat.\nAnd the dog."), closeSoftKeyboard())
            onView(tagged("time-commitment")).perform(scrollTo()).check(matches(withText("Time commitment: not set")))
            onView(tagged("time-commitment")).perform(click())
            onView(tagged("time-commitment:hours")).inRoot(isDialog()).perform(scrollTo(), click())
            onView(tagged("time-commitment")).perform(scrollTo()).check(matches(withText("Time commitment: A few hours")))
        }
        val c = TestEnv.store.checkin("c")!!
        assertEquals("Ask about the boat.\nAnd the dog.", c.description)
        assertEquals("hours", c.timeCommitment)
        // Kept in a backup.
        val back = Backup(TestEnv.ctx).parse(Backup(TestEnv.ctx).export()).checkins.single()
        assertEquals(c.description, back.description)
        assertEquals("hours", back.timeCommitment)
        // And it opens with them filled in.
        open("c").use {
            onView(tagged("checkin-description")).check(matches(withText("Ask about the boat.\nAnd the dog.")))
        }
    }

    @Test
    fun aDescriptionCanBeEditedFullScreen() {
        val long = "Steps:\n" + (1..60).joinToString("\n") { "- step $it" }
        TestEnv.reset(listOf(TestEnv.checkin("c", "Laundry").copy(description = long)))
        open("c").use {
            onView(tagged("description-full-screen")).perform(scrollTo(), click())
            TestEnv.eventually { onView(tagged("description-text")).check(matches(isDisplayed())) }
            onView(tagged("description-title")).check(matches(withText("Laundry")))
            onView(tagged("description-text")).check(matches(withText(long)))
            // It scrolls on its own: the whole page is the text.
            TestEnv.eventually {
                onView(tagged("description-text")).check { v, _ ->
                    val t = v as android.widget.TextView
                    val textHeight = t.layout?.height ?: 0
                    val room = t.height - t.totalPaddingTop - t.totalPaddingBottom
                    assertTrue("scrolls: text $textHeight px in $room px", textHeight > room && room > 0)
                }
            }
            // Cancel drops the change.
            onView(tagged("description-text")).perform(replaceText("Nothing"), closeSoftKeyboard())
            onView(tagged("description-cancel")).perform(click())
            TestEnv.eventually { onView(tagged("checkin-description")).check(matches(withText(long))) }
            assertEquals(long, TestEnv.store.checkin("c")!!.description)
            // Done keeps it, and the box on the edit page shows it.
            onView(tagged("description-full-screen")).perform(scrollTo(), click())
            TestEnv.eventually { onView(tagged("description-text")).check(matches(isDisplayed())) }
            onView(tagged("description-text")).perform(replaceText("Short now.\nTwo lines."), closeSoftKeyboard())
            onView(tagged("description-done")).perform(click())
            TestEnv.eventually { onView(tagged("checkin-description")).check(matches(withText("Short now.\nTwo lines."))) }
        }
        assertEquals("Short now.\nTwo lines.", TestEnv.store.checkin("c")!!.description)
    }

    @Test
    fun aLongDescriptionOnACardHasShowAll() {
        val long = "Steps:\n" + (1..60).joinToString("\n") { "- step $it" }
        TestEnv.reset(listOf(TestEnv.checkin("c", "Laundry").copy(description = long), TestEnv.checkin("s", "Short").copy(description = "Just this.")))
        TestEnv.store.expandedCheckin = "c"
        ActivityScenario.launch(MainActivity::class.java).use {
            TestEnv.eventually { onView(tagged("show-all:c")).perform(scrollTo()).check(matches(isDisplayed())) }
            onView(tagged("show-all:c")).perform(click())
            TestEnv.eventually { onView(tagged("description-text")).check(matches(withText(long))) }
            onView(tagged("description-close")).perform(click())
        }
        // A short one fits: no Show all.
        TestEnv.store.startTab = Store.TAB_CHECKINS
        TestEnv.store.expandedCheckin = "s"
        ActivityScenario.launch(MainActivity::class.java).use {
            TestEnv.eventually { onView(tagged("description:s")).perform(scrollTo()).check(matches(isDisplayed())) }
            onView(tagged("show-all:s")).check(matches(org.hamcrest.Matchers.not(isDisplayed())))
        }
    }

    @Test
    fun sectionsOpenOneAtATime() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Noon")))
        open("c").use {
            // Details is open to start; the rest show just their titles.
            onView(tagged("checkin-name")).check(matches(isDisplayed()))
            onView(tagged("add-trigger")).check(doesNotExist())
            onView(tagged("section-chevron:schedule")).check(matches(withText("▸")))
            // Opening Schedule folds Details.
            onView(tagged("section-header:schedule")).perform(scrollTo(), click())
            onView(tagged("add-trigger")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("checkin-name")).check(doesNotExist())
            // Then When it rings folds Schedule.
            onView(tagged("section-header:steps")).perform(scrollTo(), click())
            onView(tagged("add-step")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("add-trigger")).check(doesNotExist())
            // Tapping the open one folds it: all can be folded.
            onView(tagged("section-header:steps")).perform(scrollTo(), click())
            onView(tagged("add-step")).check(doesNotExist())
            onView(tagged("section-chevron:steps")).check(matches(withText("▸")))
            // Delete stays below the cards.
            onView(tagged("delete-checkin")).perform(scrollTo()).check(matches(withText("Delete")))
        }
    }

    @Test
    fun deleteCheckinAfterConfirming() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Doomed"), TestEnv.checkin("d", "Survivor")))
        open("c").use {
            onView(tagged("delete-checkin")).perform(scrollTo(), click())
            onView(withText("Delete")).inRoot(isDialog()).perform(click())
        }
        assertEquals(listOf("d"), TestEnv.store.checkins.map { it.id })
    }
}

/** The start page's on/off switch. */
@RunWith(AndroidJUnit4::class)
class StartPageTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    @After
    fun tearDown() = TestEnv.reset(emptyList())

    @Test
    fun cardsAreOnlyAsTallAsTheirContentSoSeveralFitOnScreen() {
        TestEnv.reset(listOf(TestEnv.checkin("a", "First check-in"), TestEnv.checkin("b", "Second check-in")))
        TestEnv.store.expandedCheckin = "a" // one open, one folded
        TestEnv.allowOverlay(true) // one less "Finish setup" item, as on a set-up phone
        try {
            ActivityScenario.launch<MainActivity>(android.content.Intent(TestEnv.ctx, MainActivity::class.java)).use {
                // No scrolling: both should be on screen right away.
                onView(withText("First check-in")).check(matches(isCompletelyDisplayed()))
                onView(withText("Second check-in")).check(matches(isCompletelyDisplayed()))
            }
        } finally {
            TestEnv.allowOverlay(false)
        }
    }

    @Test
    fun switchOnTheNameRowTurnsTheAlarmOffAndOn() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Noon")))
        TestEnv.store.expandedCheckin = "c"
        AlarmScheduler.schedule(TestEnv.ctx, TestEnv.store.checkin("c")!!)
        val am = TestEnv.ctx.getSystemService(AlarmManager::class.java)

        ActivityScenario.launch<MainActivity>(android.content.Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("toggle:c")).perform(click())
            assertFalse(TestEnv.store.checkin("c")!!.enabled)
            assertNull("alarm should be cancelled", am.nextAlarmClock)
            onView(withText(containsString("Off ·"))).check(matches(isDisplayed()))

            onView(tagged("toggle:c")).perform(click())
            assertTrue(TestEnv.store.checkin("c")!!.enabled)
            assertNotNull("alarm should be set again", am.nextAlarmClock)
        }
    }
}

/** The History page: stats are right, and fixing a day updates them. */
@RunWith(AndroidJUnit4::class)
class HistoryTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    @After
    fun tearDown() = TestEnv.reset(emptyList())

    @Test
    fun fixingADayUpdatesTheStats() {
        val soda = Question("soda", "Did you drink soda today?")
        val yesterday = LocalDate.now().minusDays(1).toString()
        val twoDaysAgo = LocalDate.now().minusDays(2).toString()
        TestEnv.reset(
            listOf(TestEnv.checkin("eve", "Evening", listOf(soda))),
            entries = mapOf(yesterday to mapOf("soda" to true), twoDaysAgo to mapOf("soda" to false)),
        )

        ActivityScenario.launch<HistoryActivity>(HistoryActivity.intent(TestEnv.ctx, "eve")).use {
            onView(withText("Last 7 days: 2 logged, 1 fully on track")).check(matches(isDisplayed()))
            onView(withText(containsString("1 of 2 days"))).perform(scrollTo()).check(matches(isDisplayed()))

            onView(withText(Days.short(yesterday))).perform(scrollTo(), click())
            onView(withText("Edit: Evening")).check(matches(isDisplayed()))
            onView(tagged("q:soda:no")).perform(scrollTo(), click())
            onView(withText("Submit")).perform(scrollTo(), click())

            onView(withText("Last 7 days: 2 logged, 2 fully on track")).check(matches(isDisplayed()))
        }
        assertEquals(mapOf("soda" to false), TestEnv.store.entry(yesterday))
    }
}

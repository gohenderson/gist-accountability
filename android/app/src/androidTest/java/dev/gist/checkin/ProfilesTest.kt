package dev.gist.checkin

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Profiles: separate setups on one phone, all of whose alarms ring. */
@RunWith(AndroidJUnit4::class)
class ProfilesTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private val ctx get() = TestEnv.ctx
    private lateinit var work: Profiles.Profile
    private val workCtx: Context get() = Profiles.scoped(ctx, work.id)

    @Before
    fun setUp() {
        TestEnv.shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        TestEnv.reset(listOf(TestEnv.checkin("home", "Home one")))
        work = Profiles.add(ctx, "Work")
    }

    @After
    fun tearDown() {
        Store(workCtx).checkins.forEach { AlarmScheduler.cancel(workCtx, it.id) }
        TestEnv.reset(emptyList())
    }

    @Test
    fun aNewProfileStartsEmptyAndKeepsItsOwnThings() {
        assertEquals(listOf("Personal", "Work"), Profiles.all(ctx).map { it.name })
        val w = Store(workCtx)
        assertTrue("starts empty", w.checkins.isEmpty())
        w.checkins = listOf(TestEnv.checkin("job", "Job one"))
        w.pauseSeconds = Store.PAUSE_CHOICES.last()
        assertEquals(listOf("home"), TestEnv.store.checkins.map { it.id })
        assertEquals(listOf("job"), Store(workCtx).checkins.map { it.id })
        assertNotEquals(TestEnv.store.pauseSeconds, Store(workCtx).pauseSeconds)
        // Its own Gist folder and devices.
        Profiles.prefs(workCtx, GistFolder.PREFS).edit().putString("root", "work-folder").commit()
        assertNull(Profiles.prefs(ctx, GistFolder.PREFS).getString("root", null))
        assertEquals("work-folder", Profiles.prefs(workCtx, GistFolder.PREFS).getString("root", null))
        // Its own files (photos, clips).
        assertEquals(ctx.filesDir, Profiles.filesDir(ctx))
        assertEquals(File(ctx.filesDir, "profiles/${work.id}"), Profiles.filesDir(workCtx))
    }

    @Test
    fun theSameCheckinInTwoProfilesHasTwoAlarms() {
        // Same id in both (a backup imported twice, say): each profile's alarm is its own.
        TestEnv.reset(listOf(TestEnv.checkin("c")))
        work = Profiles.add(ctx, "Work")
        Store(workCtx).checkins = listOf(TestEnv.checkin("c"))
        Profiles.scheduleAll(ctx)
        fun pi(c: Context) = PendingIntent.getBroadcast(
            c, (Profiles.hash(c, "c") and 0x3FFFFFFF) * 2,
            Profiles.distinct(Intent(c, AlarmReceiver::class.java), c, "ring/c/false"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )
        assertNotNull("personal's alarm", pi(ctx))
        assertNotNull("work's alarm", pi(workCtx))
        AlarmScheduler.cancel(workCtx, "c")
        assertNull("work's cancelled", pi(workCtx))
        assertNotNull("personal's still set", pi(ctx))
    }

    @Test
    fun anotherProfilesAlarmRingsAndIsAnsweredInIt() {
        val q = Question("calls", "Calls done?")
        Store(workCtx).checkins = listOf(TestEnv.checkin("job", "Job one", listOf(q)))
        assertEquals(Profiles.DEFAULT, Profiles.current(ctx)) // on Personal
        AlarmScheduler.scheduleTest(workCtx, "job", 1_000, practice = false)
        TestEnv.eventually(20_000) { assertTrue("work's alarm rings", AlarmService.running) }
        TestEnv.eventually(10_000) { assertTrue("alarm screen opens", CheckinActivity.visible) }
        onView(tagged("alarm-profile")).check(matches(withText("Work")))
        onView(tagged("start-checkin")).perform(click())
        onView(tagged("q:calls:yes")).perform(click())
        onView(withText("Submit")).perform(scrollTo(), click())
        TestEnv.eventually(10_000) { assertFalse("alarm stops", AlarmService.running) }
        // Saved in Work; Personal untouched, and still the one you're on.
        val w = Store(workCtx)
        assertTrue(w.pending.isEmpty())
        // (Whatever day it was logged on: before 4 AM it's still the day before.)
        val saved = w.allResults("job").values.flatMap { it.values }
        assertEquals("one result in Work; all results: ${dump()}", 1, saved.size)
        assertEquals(true, saved.single().answers["calls"])
        assertTrue(TestEnv.store.allResults("job").isEmpty())
        assertEquals(Profiles.DEFAULT, Profiles.current(ctx))
    }

    /** Every result and waiting row in the database, to say where something went. */
    private fun dump(): String = listOf("slot_result", "answer", "pending").joinToString(" | ") { t ->
        t + ": " + Db.get(ctx).read.query(t, null, null, null, null, null, null).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).joinToString(",") { "${c.getColumnName(it)}=${c.getString(it)}" })
            }.joinToString("; ")
        }
    } + " | work=${work.id}"

    @Test
    fun theStartPageSwitchesAndShowsOtherProfilesWaiting() {
        Store(workCtx).checkins = listOf(TestEnv.checkin("job", "Job one").copy(soundUri = Checkin.QUIET))
        Store(workCtx).addPending(Pending("job", Days.today(), "12:00"))
        Store(workCtx).startTab = Store.TAB_CHECKINS
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(tagged("profile")).check(matches(withContentDescription("Profile: Personal. Open the profile")))
            onView(tagged("profile-waiting:${work.id}")).check(matches(isDisplayed()))
            onView(tagged("profile-switch:${work.id}")).perform(click())
            TestEnv.eventually(10_000) { assertEquals(work.id, Profiles.current(ctx)) }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(tagged("profile")).check(matches(withContentDescription("Profile: Work. Open the profile")))
            onView(tagged("checkin-title:job")).check(matches(isDisplayed()))
            onView(tagged("checkin-title:home")).check(doesNotExist())
        }
    }

    @Test
    fun aProfileIsDeletedFromItsPage() {
        Store(workCtx).checkins = listOf(TestEnv.checkin("job", "Job one"))
        Profiles.setCurrent(ctx, work.id)
        ActivityScenario.launch<android.app.Activity>(ProfileActivity.intent(ctx).putExtra(Profiles.EXTRA, work.id)).use {
            onView(tagged("delete-profile")).perform(scrollTo(), click())
            onView(withText("Delete")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click())
            TestEnv.eventually(10_000) { assertEquals(Profiles.DEFAULT, Profiles.current(ctx)) }
        }
        assertEquals("only the first one left", listOf(Profiles.DEFAULT), Profiles.all(ctx).map { it.id })
        Db.get(ctx).read.rawQuery("SELECT COUNT(*) FROM checkin WHERE profile_id = ?", arrayOf(work.id)).use { c ->
            c.moveToFirst()
            assertEquals("its check-ins are gone", 0, c.getInt(0))
        }
        // The first profile can't be.
        ActivityScenario.launch<android.app.Activity>(ProfileActivity.intent(ctx)).use {
            onView(tagged("delete-profile-none")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("delete-profile")).check(doesNotExist())
        }
    }

    @Test
    fun everyPageSaysWhichProfileItIsAtTheTopRight() {
        Store(workCtx).checkins = listOf(TestEnv.checkin("job", "Job one"))
        Profiles.setCurrent(ctx, work.id)
        fun shows(i: Intent) {
            ActivityScenario.launch<android.app.Activity>(i.putExtra(Profiles.EXTRA, work.id)).use { scenario ->
                onView(tagged("profile")).check(matches(withContentDescription("Profile: Work. Open the profile")))
                scenario.onActivity { a ->
                    val v = a.window.decorView.findViewWithTag<android.view.View>("profile")
                    val at = IntArray(2).also { v.getLocationOnScreen(it) }
                    val width = a.window.decorView.width
                    assertTrue("${a.javaClass.simpleName}: at the right (${at[0] + v.width} of $width)", at[0] + v.width > width * 0.85)
                    assertTrue("${a.javaClass.simpleName}: at the top (${at[1]})", at[1] < a.window.decorView.height / 4)
                }
            }
        }
        shows(Intent(ctx, MainActivity::class.java))
        shows(Intent(ctx, SettingsActivity::class.java))
        shows(Intent(ctx, ConnectionsActivity::class.java))
        shows(ProfileActivity.intent(ctx))
        shows(BackupActivity.intent(ctx))
        shows(Intent(ctx, AboutActivity::class.java))
        shows(HistoryActivity.intent(ctx, "job"))
        shows(CheckinEditActivity.intent(ctx, "job"))
        // Tapping it opens the profile's page, from any page.
        ActivityScenario.launch<android.app.Activity>(Intent(ctx, SettingsActivity::class.java).putExtra(Profiles.EXTRA, work.id)).use {
            onView(tagged("profile")).perform(click())
            TestEnv.eventually { onView(tagged("this-profile-name")).check(matches(withText("Work"))) }
            onView(tagged("delete-profile")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("profiles")).check(doesNotExist()) // profiles are switched and made in the menu
        }
        Profiles.setCurrent(ctx, Profiles.DEFAULT)
    }

    @Test
    fun deletingAProfileClearsItAndItsAlarms() {
        Store(workCtx).checkins = listOf(TestEnv.checkin("job"))
        AlarmScheduler.schedule(workCtx, Store(workCtx).checkin("job")!!)
        File(Profiles.filesDir(workCtx), "x").writeText("x")
        assertFalse("not the first", Profiles.remove(ctx, Profiles.DEFAULT))
        Profiles.setCurrent(ctx, work.id)
        assertFalse("not the one you're on", Profiles.remove(ctx, work.id))
        Profiles.setCurrent(ctx, Profiles.DEFAULT)
        assertTrue(Profiles.remove(ctx, work.id))
        assertEquals(listOf("Personal"), Profiles.all(ctx).map { it.name })
        assertFalse(File(ctx.filesDir, "profiles/${work.id}").exists())
        // Nothing of it is left in the database.
        val left = GistDb.PROFILE_TABLES.sumOf { t ->
            Db.get(ctx).read.query(t, null, "profile_id = ?", arrayOf(work.id), null, null, null).use { it.count }
        }
        assertEquals("rows left", 0, left)
        assertTrue("its check-ins are gone", Store(Profiles.scoped(ctx, work.id)).checkins == Store.DEFAULT_CHECKINS)
        assertNull(PendingIntent.getBroadcast(
            workCtx, (Profiles.hash(workCtx, "job") and 0x3FFFFFFF) * 2,
            Profiles.distinct(Intent(workCtx, AlarmReceiver::class.java), workCtx, "ring/job/false"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ))
        assertEquals(listOf("home"), TestEnv.store.checkins.map { it.id })
    }
}

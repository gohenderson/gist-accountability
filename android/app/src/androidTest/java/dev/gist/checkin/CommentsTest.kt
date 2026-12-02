package dev.gist.checkin

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Comments on the screens. Writing, editing, deleting, your devices, connections, the shared
 * samples and the rules for each side are tested on the JVM (core's CommentsTest and
 * CommentsLinkedTest).
 */
@RunWith(AndroidJUnit4::class)
class CommentsTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }
    private val comments get() = Comments(TestEnv.ctx)

    @Before
    fun setUp() {
        TestEnv.shell("pm grant ${TestEnv.ctx.packageName} android.permission.POST_NOTIFICATIONS")
        TestEnv.allowOverlay(true)
        Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()
        dir = File(TestEnv.ctx.cacheDir, "comments-${System.nanoTime()}").apply { mkdirs() }
        links.myName = "Alex"
    }

    @After
    fun tearDown() {
        TestEnv.allowOverlay(false)
        TestEnv.store.expandedCheckin = null
        Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    @Test
    fun theCardOpensItsCommentsToWriteEditAndDelete() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        TestEnv.store.expandedCheckin = "c"
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("comments:c")).perform(scrollTo()).check(matches(withText("💬 Comment")))
            onView(tagged("comments:c")).perform(click())
            TestEnv.eventually { onView(tagged("no-comments")).check(matches(isDisplayed())) }
            onView(tagged("comment-new")).perform(scrollTo(), replaceText("Did it before coffee"), closeSoftKeyboard())
            onView(tagged("comment-send")).perform(scrollTo(), click())
            val id = comments.on("c").single().id
            TestEnv.eventually { onView(tagged("comment-text:$id")).check(matches(withText("Did it before coffee"))) }
            onView(tagged("no-comments")).check(doesNotExist())
            // Edit.
            onView(tagged("comment-edit:$id")).perform(scrollTo(), click())
            onView(tagged("comment-edit-text")).inRoot(isDialog()).perform(replaceText("Did it after coffee"))
            onView(withText("Save")).inRoot(isDialog()).perform(click())
            TestEnv.eventually { onView(tagged("comment-text:$id")).check(matches(withText("Did it after coffee"))) }
            // Delete.
            onView(tagged("comment-delete:$id")).perform(scrollTo(), click())
            onView(withText("Delete")).inRoot(isDialog()).perform(click())
            TestEnv.eventually { onView(tagged("no-comments")).check(matches(isDisplayed())) }
        }
    }

    @Test
    fun theCardSaysHowManyAndHowManyAreNew() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        comments.add("c", "Mine")
        comments.takeDeviceItems(mapOf("k:k2" to Comments.toJson(Comment("k2", "c", "Hers", "Jess", mine = false, via = "l", at = 1)).toString()))
        TestEnv.store.expandedCheckin = "c"
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("comments:c")).perform(scrollTo()).check(matches(withText("💬 2 · 1 new")))
            onView(tagged("comments:c")).perform(click())
            TestEnv.eventually { onView(tagged("comment-by:k2")).check(matches(withText(org.hamcrest.Matchers.startsWith("Jess · ")))) }
        }
        assertEquals(0, comments.unread("c"))
    }
}

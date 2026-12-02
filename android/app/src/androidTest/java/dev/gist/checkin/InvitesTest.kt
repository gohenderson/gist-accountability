package dev.gist.checkin

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.`is`
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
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

/**
 * Invites: a waiting connection shows its code on the Connections page. Codes, proofs and
 * who's let in (connections and your devices) are tested on the JVM (core's InvitesTest and
 * DevicesTest).
 */
@RunWith(AndroidJUnit4::class)
class InvitesTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }

    @Before
    fun setUp() {
        clear()
        dir = File(TestEnv.ctx.cacheDir, "invites-${System.nanoTime()}").apply { mkdirs() }
        links.myName = "Alex"
    }

    @After
    fun tearDown() {
        clear()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    private fun clear() {
        Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()
        Profiles.prefs(TestEnv.ctx, "gist-devices").edit().clear().commit()
        Store(TestEnv.ctx).tracking = false
    }

    @Test
    fun aWaitingConnectionShowsItsInvite() {
        val link = links.invite(dir.path)
        val code = links.invitation(link)!!.first.code
        ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(TestEnv.ctx)).use {
            onView(withTagValue(`is`("link:${link.id}"))).perform(scrollTo(), click())
            onView(withText("Show the code")).inRoot(isDialog()).perform(click())
            onView(withTagValue(`is`("invite-code"))).inRoot(isDialog()).check(matches(withText(code)))
            onView(withTagValue(`is`("invite-qr"))).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText("Done")).inRoot(isDialog()).perform(click())
        }
        assertNotEquals("", code)
    }
}

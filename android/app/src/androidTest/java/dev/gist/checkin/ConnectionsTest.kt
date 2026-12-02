package dev.gist.checkin

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * Connections on the pages: what they share, codes and counts, pictures, the setup link and
 * sharing from a check-in. The test plays the other copy of Gist ("Jess") with the protocol
 * directly, in a plain folder; the handshake, encryption and sharing are tested on the JVM
 * (core's ConnectionsTest).
 */
@RunWith(AndroidJUnit4::class)
class ConnectionsTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }

    @Before
    fun setUp() {
        clearLinks()
        dir = File(TestEnv.ctx.cacheDir, "link-${System.nanoTime()}").apply { mkdirs() }
        links.myName = "Alex"
    }

    @After
    fun tearDown() {
        clearLinks()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    private fun clearLinks() = Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()

    /** Jess, the other copy: her side id and keys. */
    private class Peer(val side: String = "jess", val name: String = "Jess") {
        val keys = LinkCrypto.newKeyPair()
        val pub get() = keys.first
        val priv get() = keys.second
    }

    /** Jess joins the connection waiting in [dir]: her hello, and the key she works out. */
    private fun jessJoins(jess: Peer, link: Link): ByteArray {
        val f = FileFolder(dir)
        val inv = links.invitation(link)!!.first
        val now = System.currentTimeMillis()
        LinkProtocol.writeHello(f, LinkHello(jess.side, jess.name, jess.pub,
            LinkInvites.proof(inv.token, link.id, jess.side, jess.pub, now), now))
        val mine = LinkProtocol.otherHello(f, jess.side)!!
        assertEquals(link.side, mine.side)
        assertEquals("Alex", mine.name)
        return LinkCrypto.sharedKey(jess.priv, mine.key, link.id)
    }

    /** A connection to Jess that shares [items] with you. */
    private fun connectedTo(vararg items: Checkin): Link {
        val link = links.invite(dir.path)
        val jess = Peer()
        val key = jessJoins(jess, link)
        val store = Store(TestEnv.ctx)
        val all = items.associate { it.id to store.checkinToJson(it).toString() }
        LinkProtocol.publish(FileFolder(dir), link.id, jess.side, key, 1, all, emptyList(), all)
        links.sync()
        return links.all.single()
    }

    @Test
    fun theStartPageShowsWhatTheyShareOnTheRightTab() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val link = connectedTo(
            TestEnv.checkin("hc", "Her morning").copy(description = "Stretch first"),
            Library.task("ht").copy(name = "Call the plumber", enabled = true),
        )
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("from:${link.id}")).perform(scrollTo()).check(matches(withText("From Jess")))
            onView(tagged("shared:${link.id}:hc")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withText("Stretch first")).check(matches(isDisplayed()))
            onView(tagged("shared:${link.id}:ht")).check(doesNotExist()) // a task: on the Tasks tab
            onView(tagged("tab:tasks")).perform(click())
            onView(tagged("shared:${link.id}:ht")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("shared:${link.id}:hc")).check(doesNotExist())
        }
        // Hidden: not on the start page.
        links.setShown(link.id, false)
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("from:${link.id}")).check(doesNotExist())
        }
    }

    @Test
    fun theConnectionsPageShowsTheCodeAndCounts() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val link = connectedTo(TestEnv.checkin("hc", "Her morning"))
        TestEnv.store.updateCheckin("c") { it.copy(sharedWith = setOf(link.id)) }
        ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(TestEnv.ctx)).use {
            onView(tagged("link:${link.id}:name")).check(matches(withText("Jess")))
            onView(tagged("link:${link.id}:type")).check(matches(withText("Person · Manual")))
            onView(tagged("link:${link.id}:extra")).check(matches(withText("You share 1 item · they share 1 item")))
            onView(tagged("link:${link.id}")).perform(scrollTo(), click())
            onView(tagged("link-code:${link.id}")).inRoot(isDialog()).check(matches(withText(org.hamcrest.Matchers.startsWith("Code ${link.code}"))))
            onView(tagged("link-shown:${link.id}")).inRoot(isDialog()).perform(click())
        }
        assertFalse(links.get(link.id)!!.shown)
    }

    private fun jpeg(color: Int): ByteArray {
        val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun profilePicturesGoBothWaysAndShowOnTheirCard() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val red = android.graphics.Bitmap.createBitmap(ProfilePicture.SIDE, ProfilePicture.SIDE, android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.RED) }
        ProfilePicture.save(TestEnv.ctx, Profiles.DEFAULT, red)
        val link = links.invite(dir.path)
        val jess = Peer()
        val key = jessJoins(jess, link)
        links.sync()
        // Yours goes to her, with what you share.
        val (_, got) = LinkProtocol.receive(FileFolder(dir), link.id, link.side, key, 0, emptyMap())
        val mine = java.util.Base64.getDecoder().decode(JSONObject(got.getValue(Connections.PICTURE_KEY)).getString("jpg"))
        val pixel = ProfilePicture.decode(mine)!!.getPixel(10, 10)
        assertTrue("red", android.graphics.Color.red(pixel) > 200 && android.graphics.Color.blue(pixel) < 60)
        // Hers comes to you: on her card, not among what she shares.
        val hers = mapOf(Connections.PICTURE_KEY to JSONObject().put("jpg", java.util.Base64.getEncoder().encodeToString(jpeg(android.graphics.Color.BLUE))).toString())
        LinkProtocol.publish(FileFolder(dir), link.id, jess.side, key, 1, hers, emptyList(), hers)
        links.sync()
        val l = links.all.single()
        assertTrue(links.shared(l).isEmpty())
        val theirs = links.picture(l)!!.getPixel(10, 10)
        assertTrue("blue", android.graphics.Color.blue(theirs) > 200 && android.graphics.Color.red(theirs) < 60)
        ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(TestEnv.ctx)).use { s ->
            s.onActivity { a ->
                assertTrue(a.window.decorView.findViewWithTag<AvatarView>("link:${link.id}:avatar").showsPicture)
            }
        }
        // Too big a picture is ignored.
        val huge = mapOf(Connections.PICTURE_KEY to JSONObject().put("jpg", java.util.Base64.getEncoder().encodeToString(ByteArray(ProfilePicture.MAX_BYTES + 1))).toString())
        LinkProtocol.publish(FileFolder(dir), link.id, jess.side, key, 2, huge, emptyList(), huge)
        links.sync()
        assertNull(links.picture(links.all.single()))
    }

    @Test
    fun theSetupLinkAsksForYourNameThenThisDevicesName() {
        TestEnv.reset(emptyList())
        links.myName = ""
        Devices(TestEnv.ctx).name = ""
        ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(TestEnv.ctx)).use { s ->
            onView(tagged("setup-link:text")).check(matches(withText("Set your name ›")))
            s.onActivity { a ->
                val col = a.window.decorView.findViewWithTag<android.view.View>("setup-link")
                val button = a.window.decorView.findViewWithTag<android.view.View>("new-connection")
                assertTrue("above + New connection", IntArray(2).also { col.getLocationOnScreen(it) }[1] <
                    IntArray(2).also { button.getLocationOnScreen(it) }[1])
            }
            onView(tagged("setup-link")).perform(click())
            TestEnv.eventually { onView(tagged("my-name")).check(matches(isDisplayed())) }
            onView(tagged("my-name")).perform(androidx.test.espresso.action.ViewActions.replaceText("Alex"))
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            androidx.test.espresso.Espresso.pressBack()
            TestEnv.eventually { onView(tagged("setup-link:text")).check(matches(withText("Name this device ›"))) }
            assertEquals("Alex", links.myName)
            onView(tagged("setup-link")).perform(click())
            TestEnv.eventually { onView(tagged("device-name")).check(matches(isDisplayed())) }
            onView(tagged("device-name")).perform(androidx.test.espresso.action.ViewActions.replaceText("Pixel"))
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            androidx.test.espresso.Espresso.pressBack()
            TestEnv.eventually { onView(tagged("new-connection")).check(matches(isDisplayed())) }
            onView(tagged("setup-link")).check(doesNotExist())
        }
        assertEquals("Pixel", Devices(TestEnv.ctx).name)
    }

    @Test
    fun shareWithOnACheckinsPage() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val link = connectedTo()
        ActivityScenario.launch<CheckinEditActivity>(CheckinEditActivity.intent(TestEnv.ctx, "c")).use {
            onView(tagged("share-with")).perform(scrollTo()).check(matches(withText("Shared with: nobody")))
            onView(tagged("share-with")).perform(click())
            onView(withText("Jess")).inRoot(isDialog()).perform(click())
            onView(withText("Done")).inRoot(isDialog()).perform(click())
            onView(tagged("share-with")).perform(scrollTo()).check(matches(withText("Shared with: Jess")))
        }
        assertEquals(setOf(link.id), TestEnv.store.checkin("c")!!.sharedWith)
    }
}

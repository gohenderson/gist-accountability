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
 * Invites: joining a connection or your devices takes a code passed outside the folder (a QR
 * code, or typed), so only whoever saw it can join. Here: your devices and the page; codes,
 * proofs and connections' invites are tested on the JVM (core's InvitesTest).
 */
@RunWith(AndroidJUnit4::class)
class InvitesTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }
    private val devices get() = Devices(TestEnv.ctx) { FileFolder(File(it)) }
    private val f get() = FileFolder(dir)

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

    /** Someone joins [scope] as [side], proving [token] at [at]. */
    private fun hello(side: String, pub: String, token: ByteArray, scope: String, at: Long = System.currentTimeMillis()) =
        LinkHello(side, side, pub, LinkInvites.proof(token, scope, side, pub, at), at)

    @Test
    fun devicesLetInOnlyTheOneWithTheirInvite() {
        devices.setUp(dir.path)
        val group = JSONObject(String(File(dir, Devices.MARKER).readBytes())).getString("group")
        val (inv, _) = devices.invitation()!!
        assertEquals('d', inv.kind)
        // A device without the invite gets no key.
        LinkProtocol.writeHello(f, LinkHello("eve", "Eve", LinkCrypto.newKeyPair().first))
        devices.sync()
        assertNull(f.read("from-${devices.side}/key-eve.gist"))
        // The tablet with it does; then it's used up.
        LinkProtocol.writeHello(f, hello("tab", LinkCrypto.newKeyPair().first, inv.token, group))
        devices.sync()
        assertNotNull(f.read("from-${devices.side}/key-tab.gist"))
        LinkProtocol.writeHello(f, hello("tab2", LinkCrypto.newKeyPair().first, inv.token, group))
        devices.sync()
        assertNull("used once", f.read("from-${devices.side}/key-tab2.gist"))
        assertFalse("a new invite next time", devices.invitation()!!.first.token.contentEquals(inv.token))
    }

    @Test
    fun aJoiningDeviceTakesTheKeyOnlyFromItsInviter() {
        val group = "g1"
        f.write(Devices.MARKER, JSONObject().put("format", Devices.FORMAT).put("group", group).toString().toByteArray())
        val tablet = LinkCrypto.newKeyPair()
        val eve = LinkCrypto.newKeyPair()
        LinkProtocol.writeHello(f, LinkHello("tab", "Tablet", tablet.first))
        LinkProtocol.writeHello(f, LinkHello("eve", "Eve", eve.first))
        val inv = LinkInvite('d', LinkInvites.fingerprint(tablet.first), LinkInvites.newToken())
        assertNull(devices.join(dir.path, inv))
        val phone = LinkProtocol.hello(f, devices.side)!!
        assertTrue(LinkInvites.proves(phone, inv.token, group, Long.MAX_VALUE))
        // Eve offers a key of her own: ignored.
        val evil = ByteArray(32) { 7 }
        val eveName = "from-eve/key-${devices.side}.gist"
        f.write(eveName, LinkCrypto.seal(LinkCrypto.sharedKey(eve.second, phone.key, group), "$group/$eveName", evil))
        devices.sync()
        assertFalse(devices.ready)
        // The tablet's: taken.
        val key = ByteArray(32) { 1 }
        val name = "from-tab/key-${devices.side}.gist"
        f.write(name, LinkCrypto.seal(LinkCrypto.sharedKey(tablet.second, phone.key, group), "$group/$name", key))
        devices.sync()
        assertTrue(devices.ready)
        // An invite that isn't from anyone there.
        Devices(TestEnv.ctx) { FileFolder(File(it)) }.leave()
        assertEquals(Devices.JoinProblem.NOT_THEIR_INVITE,
            devices.join(dir.path, LinkInvite('d', LinkInvites.fingerprint(LinkCrypto.newKeyPair().first), inv.token)))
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

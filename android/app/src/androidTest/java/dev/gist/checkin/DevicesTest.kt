package dev.gist.checkin

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Your own devices on the phone: the Connections page's status, the profile's real picture,
 * and Ring on this device. The test plays your tablet (another device) through the protocol,
 * in a plain folder; the rest is tested on the JVM (core's DevicesTest).
 */
@RunWith(AndroidJUnit4::class)
class DevicesTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val devices get() = Devices(TestEnv.ctx) { FileFolder(File(it)) }
    private val store get() = Store(TestEnv.ctx)
    private val tab = "tablet"
    private val tabKeys = LinkCrypto.newKeyPair()
    private var tabSeq = 0
    private var tabSent = mapOf<String, String>()

    @Before
    fun setUp() {
        clear()
        dir = File(TestEnv.ctx.cacheDir, "devices-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        clear()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    private fun clear() {
        Profiles.prefs(TestEnv.ctx, "gist-devices").edit().clear().commit()
        store.tracking = false
        store.ringHere = true
        Backgrounds.deleteAll(TestEnv.ctx)
    }

    private val f get() = FileFolder(dir)
    private fun group() = JSONObject(String(File(dir, Devices.MARKER).readBytes())).getString("group")

    /** The tablet joins the devices this phone set up, and gets the key once the phone lets it in. */
    private fun tabletJoins(): ByteArray {
        val inv = devices.invitation()!!.first
        val now = System.currentTimeMillis()
        LinkProtocol.writeHello(f, LinkHello(tab, "Tablet", tabKeys.first,
            LinkInvites.proof(inv.token, group(), tab, tabKeys.first, now), now))
        devices.sync()
        val phone = LinkProtocol.hello(f, devices.side)!!
        val name = "from-${devices.side}/key-$tab.gist"
        return Devices.keyOf(LinkCrypto.open(LinkCrypto.sharedKey(tabKeys.second, phone.key, group()), "${group()}/$name", f.read(name)!!)!!)!!
    }

    /** The tablet publishes [items] (everything it has now). */
    private fun tabletHas(key: ByteArray, items: Map<String, String>) {
        val (set, removed) = LinkProtocol.diff(tabSent, items)
        tabSeq++
        LinkProtocol.publish(f, group(), tab, key, tabSeq, set, removed, items)
        tabSent = items
    }

    private fun phoneHas(key: ByteArray) = LinkProtocol.receive(f, group(), devices.side, key, 0, emptyMap()).second

    @Test
    fun theConnectionsPageShowsEachDevicesStatus() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        devices.setUp(dir.path)
        tabletJoins()
        devices.sync()
        val behind = Regex("\\d+ changes? behind · heard from (today|yesterday) .*")
        ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(TestEnv.ctx)).use {
            onView(tagged("device:$tab:name")).check(matches(withText("Tablet")))
            onView(tagged("device:$tab:extra")).check { v, e -> e?.let { throw it }; assertTrue((v as android.widget.TextView).text.toString(), behind.matches(v.text)) }
            onView(tagged("device:$tab")).perform(scrollTo(), click())
            onView(tagged("device-status:$tab")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .check { v, e -> e?.let { throw it }; assertTrue((v as android.widget.TextView).text.toString(), behind.matches(v.text)) }
        }
    }

    private fun picture(color: Int, at: Long): String {
        val b = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val jpeg = java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        return JSONObject().put("jpg", java.util.Base64.getEncoder().encodeToString(jpeg)).put("at", at).toString()
    }

    @Test
    fun theProfilePictureGoesToYourDevicesAndTheLaterChangeWins() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val green = android.graphics.Bitmap.createBitmap(ProfilePicture.SIDE, ProfilePicture.SIDE, android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.GREEN) }
        ProfilePicture.save(TestEnv.ctx, Profiles.DEFAULT, green)
        val setHere = ProfilePicture.changedAt(TestEnv.ctx, Profiles.DEFAULT)
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        val sent = JSONObject(phoneHas(key).getValue(Devices.PICTURE))
        assertEquals(setHere, sent.getLong("at"))
        assertTrue(sent.getString("jpg").isNotEmpty())
        // An older one from the tablet loses; a newer one wins.
        tabletHas(key, mapOf(Devices.PICTURE to picture(android.graphics.Color.RED, setHere - 1000)))
        devices.sync()
        assertEquals(android.graphics.Color.GREEN, ProfilePicture.bitmap(TestEnv.ctx, Profiles.DEFAULT)!!.getPixel(5, 5))
        val later = System.currentTimeMillis() + 60_000
        tabletHas(key, mapOf(Devices.PICTURE to picture(android.graphics.Color.BLUE, later)))
        assertTrue(devices.sync())
        val px = ProfilePicture.bitmap(TestEnv.ctx, Profiles.DEFAULT)!!.getPixel(5, 5)
        assertTrue("blue", android.graphics.Color.blue(px) > 200 && android.graphics.Color.red(px) < 60)
        assertEquals(ProfilePicture.SIDE, ProfilePicture.bitmap(TestEnv.ctx, Profiles.DEFAULT)!!.width)
        assertEquals(later, ProfilePicture.changedAt(TestEnv.ctx, Profiles.DEFAULT))
        // Removed there: removed here.
        tabletHas(key, mapOf(Devices.PICTURE to JSONObject().put("jpg", "").put("at", later + 1).toString()))
        assertTrue(devices.sync())
        assertFalse(ProfilePicture.has(TestEnv.ctx, Profiles.DEFAULT))
        // Not a picture: ignored.
        tabletHas(key, mapOf(Devices.PICTURE to JSONObject().put("jpg", "bm90IGFuIGltYWdl").put("at", later + 2).toString()))
        devices.sync()
        assertFalse(ProfilePicture.has(TestEnv.ctx, Profiles.DEFAULT))
    }

    @Test
    fun whenThisDeviceDoesntRingItWaitsAndCanBeDismissed() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        store.ringHere = false
        val day = Days.today()
        store.markRang(day, "c", "12:00")
        store.addPending(Pending("c", day, "12:00"))
        TestEnv.store.expandedCheckin = "c"
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("waiting:c")).perform(scrollTo()).check(matches(isDisplayed()))
            onView(tagged("waiting-dismiss:c")).perform(scrollTo(), click())
        }
        assertEquals(SlotResult.DISMISSED, store.result(day, "c", "12:00")!!.status)
        assertTrue(store.pending.none { it.checkinId == "c" })
    }

    @Test
    fun theThisDevicePageSetsRingingForThisDevice() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        ActivityScenario.launch<SettingsActivity>(SettingsActivity.intent(TestEnv.ctx, SettingsActivity.SECTION_DEVICE)).use {
            onView(tagged("ring-here")).perform(scrollTo(), click())
            onView(withText(org.hamcrest.Matchers.containsString("Check-ins don't ring here"))).perform(scrollTo())
                .check(matches(isDisplayed()))
        }
        assertFalse(store.ringHere)
    }

    private fun setting(v: String, at: Long) = JSONObject().put("v", v).put("at", at).toString()
    private fun order(ids: List<String>, at: Long) = JSONObject().put("ids", org.json.JSONArray(ids)).put("at", at).toString()
    private fun ids(json: String) = JSONObject(json).getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } }

    // ------------------------------------------------------------ photos, videos and clips

    private val ctx get() = TestEnv.ctx
    private fun sha(b: ByteArray) = DeviceMedia.sha256(b)
    private fun media(files: Map<String, ByteArray>, at: Long) =
        JSONObject().put("files", JSONObject(files.mapValues { sha(it.value) } as Map<*, *>)).put("at", at).toString()

    /** The tablet puts [bytes] in the folder, as the devices share files. */
    private fun tabletUploads(key: ByteArray, bytes: ByteArray) {
        val blob = DeviceMedia.blobName(sha(bytes))
        f.write("from-$tab/$blob", LinkCrypto.seal(key, "${group()}/$blob", bytes))
    }

    // ------------------------------------------------------------ leaving and removing

    private val devPrefs get() = Profiles.prefs(TestEnv.ctx, "gist-devices")

    /** Another device [s] joins with an invite from this phone and is let in: the key it gets. */
    private fun deviceJoins(s: String, keys: Pair<String, String>): ByteArray {
        val inv = devices.invitation()!!.first
        val now = System.currentTimeMillis()
        LinkProtocol.writeHello(f, LinkHello(s, s, keys.first, LinkInvites.proof(inv.token, group(), s, keys.first, now), now))
        devices.sync()
        val phone = LinkProtocol.hello(f, devices.side)!!
        val name = "from-${devices.side}/key-$s.gist"
        return Devices.keyOf(LinkCrypto.open(LinkCrypto.sharedKey(keys.second, phone.key, group()), "${group()}/$name", f.read(name)!!)!!)!!
    }

    /** This phone's latest snapshot, opened with [key] (null if it can't be). */
    private fun snapshotWith(key: ByteArray): ByteArray? {
        val name = "from-${devices.side}/snapshot.gist"
        return LinkCrypto.open(key, "${group()}/$name", f.read(name)!!)
    }

    /** The new key sealed for [s] by [from], as [s] opens it: (generation, key, removed). */
    private fun rekeyFor(s: String, keys: Pair<String, String>, from: String): Triple<Int, ByteArray, Set<String>>? {
        val name = "from-$from/rekey-$s.gist"
        val sealed = f.read(name) ?: return null
        val h = LinkProtocol.hello(f, from)!!
        val o = JSONObject(String(LinkCrypto.open(LinkCrypto.sharedKey(keys.second, h.key, group()), "${group()}/$name", sealed)!!))
        val rm = o.getJSONArray("removed").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        return Triple(o.getInt("epoch"), java.util.Base64.getDecoder().decode(o.getString("key")), rm)
    }

    // ------------------------------------------------------------ tidying the folder

}

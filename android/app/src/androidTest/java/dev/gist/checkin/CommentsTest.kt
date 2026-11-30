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
 * Comments: writing, editing and deleting yours; on your devices; and with a connection (the test
 * plays Jess, the other copy, through the protocol), where each side can only change its own.
 */
@RunWith(AndroidJUnit4::class)
class CommentsTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }
    private val comments get() = Comments(TestEnv.ctx)

    private lateinit var link: Link
    private lateinit var key: ByteArray
    private val jess = "jess"
    private var jessSeq = 0
    private var jessSent = mapOf<String, String>()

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

    private fun connect(mine: List<Checkin> = emptyList()) {
        TestEnv.reset(mine)
        link = links.invite(dir.path)
        val (pub, priv) = LinkCrypto.newKeyPair()
        val inv = links.invitation(link)!!.first
        val now = System.currentTimeMillis()
        LinkProtocol.writeHello(FileFolder(dir), LinkHello(jess, "Jess", pub, LinkInvites.proof(inv.token, link.id, jess, pub, now), now))
        key = LinkCrypto.sharedKey(priv, link.publicKey, link.id)
        links.sync()
        link = links.all.single()
    }

    /** Jess publishes [items] (her whole share now). */
    private fun jessShares(items: List<Checkin>, extra: Map<String, String> = emptyMap()) {
        val now = items.associate { it.id to TestEnv.store.checkinToJson(it).toString() }.toMutableMap()
        now.putAll(extra)
        val (set, removed) = LinkProtocol.diff(jessSent, now)
        jessSeq++
        LinkProtocol.publish(FileFolder(dir), link.id, jess, key, jessSeq, set, removed, now)
        jessSent = now
        links.sync()
    }

    private fun whatJessReads(): Map<String, String> =
        LinkProtocol.receive(FileFolder(dir), link.id, link.side, key, 0, emptyMap()).second

    /** A comment as Jess sends it. */
    private fun jessComment(on: String, item: String, text: String, at: Long = 1_000, updatedAt: Long = at, deleted: Boolean = false) =
        JSONObject().put("on", on).put("item", item).put("name", "Jess").put("text", text).put("at", at).put("updatedAt", updatedAt)
            .apply { if (deleted) put("deleted", true) }.toString()

    private fun herTask(id: String, name: String) = Library.task(id).copy(name = name, enabled = true, linkedAssignee = Store.LINK_ANYONE)

    @Test
    fun yoursCanBeWrittenEditedAndDeleted() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val c = comments.add("c", "  Good start  ", now = 1_000)!!
        assertEquals("Good start", c.text)
        assertNull("not an empty one", comments.add("c", "   "))
        assertEquals(listOf("Good start"), comments.on("c").map { it.text })
        assertEquals("yours aren't new to you", 0, comments.unread("c"))
        assertTrue(comments.edit(c.id, "Great start", now = 2_000))
        assertEquals("Great start", comments.get(c.id)!!.text)
        assertTrue(comments.delete(c.id, now = 3_000))
        assertTrue(comments.on("c").isEmpty())
        assertTrue("kept as a tombstone, so the delete spreads", comments.get(c.id)!!.deleted)
        // Deleting the check-in takes its comments with it.
        comments.add("c", "Again")
        TestEnv.store.checkins = emptyList()
        assertTrue(comments.all().none { it.thread == "c" })
    }

    @Test
    fun yourDevicesTakeTheLaterChange() {
        TestEnv.reset(listOf(TestEnv.checkin("c", "Daily")))
        val mine = Comment("k1", "c", "From my tablet", "Alex", mine = true, at = 1_000)
        val hers = Comment("k2", "c", "From Jess", "Jess", mine = false, via = "l1", at = 1_100)
        val items = mapOf("k:k1" to Comments.toJson(mine).toString(), "k:k2" to Comments.toJson(hers).toString())
        val news = comments.takeDeviceItems(items, now = 5_000)!!
        assertEquals("only someone else's is news", listOf("k2"), news.map { it.id })
        assertEquals(listOf("From my tablet", "From Jess"), comments.on("c").map { it.text })
        assertTrue(comments.get("k1")!!.mine)
        assertEquals(1, comments.unread("c"))
        comments.markSeen("c", now = 6_000)
        assertEquals(0, comments.unread("c"))
        // An older copy changes nothing; a newer one wins.
        assertNull(comments.takeDeviceItems(items))
        val edited = mine.copy(text = "Edited on my tablet", updatedAt = 2_000)
        assertNotNull(comments.takeDeviceItems(mapOf("k:k1" to Comments.toJson(edited).toString())))
        assertEquals("Edited on my tablet", comments.get("k1")!!.text)
        // Every comment goes out to your devices.
        assertEquals(setOf("k:k1", "k:k2"), comments.deviceItems().keys)
    }

    /** shared/sync/files/comments.json: comments as each app sends them (the iPhone app's CommentsTests reads it too). */
    @Test
    fun theSharedSamples() {
        TestEnv.reset(emptyList())
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        val v = JSONObject(assets.open("comments.json").bufferedReader().use { it.readText() })
        fun items(k: String): Map<String, String> = v.getJSONObject(k).let { o -> o.keys().asSequence().associateWith { o.getJSONObject(it).toString() } }
        val mine = v.getJSONArray("mine").let { a ->
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val ids = o.getJSONArray("sharedWith").let { s -> (0 until s.length()).map { s.getString(it) }.toSet() }
                TestEnv.checkin(o.getString("id"), o.getString("id")).copy(sharedWith = ids)
            }
        }
        val l = Link(id = v.getString("linkId"), folder = "", side = "me", publicKey = "", privateKey = "")
        assertNotNull(comments.takeLinkItems(l, items("link"), mine))
        val expect = v.getJSONObject("expect")
        expect.keys().forEach { thread ->
            val texts = expect.getJSONArray(thread).let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(thread, texts, comments.on(thread).map { it.text })
        }
        assertTrue(comments.get("j3")!!.deleted)
        // From your other device: yours stays yours; one already here from the connection is only updated if newer.
        assertNotNull(comments.takeDeviceItems(items("device")))
        assertTrue(comments.get("k1")!!.mine)
        assertEquals(listOf("From my tablet", "Nice walk"), comments.on("walk").map { it.text })
    }

    @Test
    fun onSomethingTheyShareYouSendOnlyYours() {
        connect()
        jessShares(listOf(herTask("t", "Call the plumber")),
            mapOf("~c:j1" to jessComment("t", "sender", "Call before 5")))
        val thread = comments.threadOf(link, links.shared(link).single())
        assertEquals("${link.id}/t", thread)
        assertEquals("comments aren't shared check-ins", listOf("t"), links.shared(link).map { it.id })
        val got = comments.on(thread).single()
        assertEquals("Call before 5", got.text)
        assertEquals("Jess", got.authorName)
        assertEquals(1, comments.unread(thread))
        // The copy you add has the same comments.
        val added = links.addToMyList(link, links.shared(link).single())!!
        assertEquals(thread, comments.threadOf(added))
        // Yours goes to her, on her task.
        val mine = comments.add(thread, "Will do")!!
        links.sync()
        val sent = JSONObject(whatJessReads().getValue("~c:${mine.id}"))
        assertEquals("t", sent.getString("on"))
        assertEquals("you", sent.getString("item"))
        assertEquals("Alex", sent.getString("name"))
        assertTrue("hers aren't sent back", "~c:j1" !in whatJessReads())
        // She edits hers; she can't change yours.
        jessShares(listOf(herTask("t", "Call the plumber")), mapOf(
            "~c:j1" to jessComment("t", "sender", "Call before 6", updatedAt = 2_000),
            "~c:${mine.id}" to jessComment("t", "sender", "Changed by Jess", updatedAt = Long.MAX_VALUE / 2),
        ))
        assertEquals("Call before 6", comments.get("j1")!!.text)
        assertEquals("Will do", comments.get(mine.id)!!.text)
        // She deletes hers.
        jessShares(listOf(herTask("t", "Call the plumber")), mapOf("~c:j1" to jessComment("t", "sender", "", updatedAt = 3_000, deleted = true)))
        assertEquals(listOf("Will do"), comments.on(thread).map { it.text })
    }

    @Test
    fun onYoursEveryoneItsSharedWithSeesTheSameThread() {
        connect()
        val mine = TestEnv.checkin("c", "Walk").copy(sharedWith = setOf(link.id))
        val private = TestEnv.checkin("p", "Private")
        TestEnv.store.checkins = listOf(mine, private)
        links.sync()
        // Her comment on yours is taken; one on something you don't share with her isn't.
        jessShares(emptyList(), mapOf(
            "~c:j1" to jessComment("c", "you", "Nice walk"),
            "~c:j2" to jessComment("p", "you", "Peeking"),
        ))
        assertEquals(listOf("Nice walk"), comments.on("c").map { it.text })
        assertTrue(comments.on("p").isEmpty())
        assertNull(comments.get("j2"))
        // Yours, and hers, go out on your item (so everyone it's shared with sees them all).
        val reply = comments.add("c", "Thanks")!!
        comments.add("p", "Just for me")
        links.sync()
        val reads = whatJessReads()
        assertEquals("sender", JSONObject(reads.getValue("~c:${reply.id}")).getString("item"))
        assertEquals("c", JSONObject(reads.getValue("~c:${reply.id}")).getString("on"))
        assertEquals("Jess", JSONObject(reads.getValue("~c:j1")).getString("name"))
        assertEquals("only what's shared with her", 2, reads.keys.count { it.startsWith("~c:") })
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

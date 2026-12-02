package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Comments through a connection, on the JVM: on something they share, and on yours. The test
 * plays Jess, the other copy, through the protocol. The emulator's CommentsTest has the pages.
 */
class CommentsLinkedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val links get() = phone.links
    private val comments get() = phone.comments
    private val store get() = phone.store
    private lateinit var dir: File
    private lateinit var link: Link
    private lateinit var key: ByteArray
    private val jess = "jess"
    private var jessSeq = 0
    private var jessSent = mapOf<String, String>()

    @Before
    fun setUp() {
        dir = tmp.newFolder("link")
    }

    private fun connect() {
        link = links.invite(dir.path)
        val (pub, priv) = LinkCrypto.newKeyPair()
        val inv = links.invitation(link)!!.first
        val now = phone.clock.now()
        LinkProtocol.writeHello(FileFolder(dir), LinkHello(jess, "Jess", pub, LinkInvites.proof(inv.token, link.id, jess, pub, now), now))
        key = LinkCrypto.sharedKey(priv, link.publicKey, link.id)
        links.sync()
        link = links.all.single()
    }

    /** Jess publishes [items] (her whole share now). */
    private fun jessShares(items: List<Checkin>, extra: Map<String, String> = emptyMap()) {
        val now = items.associate { it.id to store.checkinToJson(it).toString() }.toMutableMap()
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
    fun onSomethingTheyShareYouSendOnlyYours() {
        connect()
        jessShares(listOf(herTask("t", "Call the plumber")),
            mapOf("~c:j1" to jessComment("t", "sender", "Call before 5")))
        val thread = comments.threadOf(link.id, links.shared(link).single())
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
        val mine = phone.daily("c", "Walk").copy(sharedWith = setOf(link.id))
        val private = phone.daily("p", "Private")
        store.checkins = listOf(mine, private)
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
    }}

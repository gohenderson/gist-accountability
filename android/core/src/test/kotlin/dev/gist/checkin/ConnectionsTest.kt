package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Connections on the JVM: the handshake, encryption, publishing and reading a shared folder.
 * The test plays the other copy of Gist ("Jess") with the protocol directly, in a plain folder.
 * The emulator's ConnectionsTest has the pages.
 */
class ConnectionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val links get() = phone.links
    private val store get() = phone.store
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = tmp.newFolder("link")
    }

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
        val now = phone.clock.now()
        LinkProtocol.writeHello(f, LinkHello(jess.side, jess.name, jess.pub,
            LinkInvites.proof(inv.token, link.id, jess.side, jess.pub, now), now))
        val mine = LinkProtocol.otherHello(f, jess.side)!!
        assertEquals(link.side, mine.side)
        assertEquals("Alex", mine.name)
        return LinkCrypto.sharedKey(jess.priv, mine.key, link.id)
    }

    @Test
    fun bothSidesWorkOutTheSameKeyAndCode() {
        val a = LinkCrypto.newKeyPair()
        val b = LinkCrypto.newKeyPair()
        val k1 = LinkCrypto.sharedKey(a.second, b.first, "link1")
        val k2 = LinkCrypto.sharedKey(b.second, a.first, "link1")
        assertArrayEquals(k1, k2)
        assertEquals(32, k1.size)
        assertFalse("another connection, another key", k1.contentEquals(LinkCrypto.sharedKey(a.second, b.first, "link2")))
        assertEquals(LinkCrypto.code(a.first, b.first), LinkCrypto.code(b.first, a.first))
        assertTrue(LinkCrypto.code(a.first, b.first).matches(Regex("[0-9A-F]{4}-[0-9A-F]{4}")))
    }

    @Test
    fun sealedFilesOpenOnlyWithTheKeyWhereTheyWereWritten() {
        val key = LinkCrypto.sharedKey(LinkCrypto.newKeyPair().second, LinkCrypto.newKeyPair().first, "l")
        val sealed = LinkCrypto.seal(key, "l/from-a/000001.gist", "hello".toByteArray())
        assertFalse("it's not readable as is", String(sealed).contains("hello"))
        assertEquals("hello", String(LinkCrypto.open(key, "l/from-a/000001.gist", sealed)!!))
        assertNull("moved to another name", LinkCrypto.open(key, "l/from-a/000002.gist", sealed))
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull("changed", LinkCrypto.open(key, "l/from-a/000001.gist", tampered))
        val other = LinkCrypto.sharedKey(LinkCrypto.newKeyPair().second, LinkCrypto.newKeyPair().first, "l")
        assertNull("someone else's key", LinkCrypto.open(other, "l/from-a/000001.gist", sealed))
    }

    @Test
    fun changesAreNumberedAndASnapshotCatchesUp() {
        val f = FileFolder(dir)
        val key = LinkCrypto.hkdf("s".toByteArray(), "l".toByteArray(), "i".toByteArray(), 32)
        val v1 = mapOf("a" to """{"n":1}""", "b" to """{"n":2}""")
        LinkProtocol.publish(f, "l", "me", key, 1, v1, emptyList(), v1)
        val v2 = mapOf("a" to """{"n":3}""", "c" to """{"n":4}""")
        val (set, removed) = LinkProtocol.diff(v1, v2)
        assertEquals(mapOf("a" to """{"n":3}""", "c" to """{"n":4}"""), set)
        assertEquals(listOf("b"), removed)
        LinkProtocol.publish(f, "l", "me", key, 2, set, removed, v2)

        fun norm(m: Map<String, String>) = m.mapValues { JSONObject(it.value).toString() }
        // From the start, step by step.
        val (seq, got) = LinkProtocol.receive(f, "l", "me", key, 0, emptyMap())
        assertEquals(2, seq)
        assertEquals(norm(v2), norm(got))
        // Up to date: nothing new.
        assertEquals(2, LinkProtocol.receive(f, "l", "me", key, 2, got).first)
        // A missing change (cleaned out): the snapshot catches up.
        File(dir, "from-me/000001.gist").delete()
        val (seq2, got2) = LinkProtocol.receive(f, "l", "me", key, 0, emptyMap())
        assertEquals(2, seq2)
        assertEquals(norm(v2), norm(got2))
        // The wrong key reads nothing.
        val wrong = LinkCrypto.hkdf("x".toByteArray(), "l".toByteArray(), "i".toByteArray(), 32)
        assertEquals(0 to emptyMap<String, String>(), LinkProtocol.receive(f, "l", "me", wrong, 0, emptyMap()))
    }

    @Test
    fun inviteThenJoinThenShareBothWays() {
        store.checkins = listOf(phone.daily("c", "Daily"), Library.task("t").copy(name = "Fix the fence", enabled = true))
        val link = links.invite(dir.path)
        assertTrue(File(dir, LinkProtocol.MARKER).isFile)
        assertFalse(link.connected)
        assertNull("nothing to share yet", links.all.single().code)

        // Jess joins; the next sync notices.
        val jess = Peer()
        val key = jessJoins(jess, link)
        links.sync()
        val connected = links.all.single()
        assertTrue(connected.connected)
        assertEquals("Jess", connected.peerName)
        assertEquals(LinkCrypto.code(jess.pub, connected.publicKey), connected.code)
        assertArrayEquals(key, connected.key())

        // Share the task with her: she reads it (and only it).
        store.updateCheckin("t") { it.copy(sharedWith = setOf(link.id)) }
        links.sync()
        val (seq, got) = LinkProtocol.receive(FileFolder(dir), link.id, link.side, key, 0, emptyMap())
        assertTrue(seq >= 1)
        assertEquals(setOf("t"), got.keys)
        assertEquals("Fix the fence", JSONObject(got["t"]!!).getString("name"))
        assertFalse("who else it's shared with stays private", JSONObject(got["t"]!!).has("sharedWith"))
        assertFalse("nothing on disk is readable", File(dir, "from-${link.side}").listFiles()!!
            .filter { it.name.endsWith(".gist") }.any { it.readText(Charsets.ISO_8859_1).contains("fence") })

        // Rename it: one more change.
        store.updateCheckin("t") { it.copy(name = "Fix the gate") }
        links.sync()
        val (seq2, got2) = LinkProtocol.receive(FileFolder(dir), link.id, link.side, key, seq, got)
        assertEquals(seq + 1, seq2)
        assertEquals("Fix the gate", JSONObject(got2["t"]!!).getString("name"))
        // Nothing changed: nothing published.
        links.sync()
        assertEquals(seq2, links.all.single().sentSeq)

        // She shares a task with you: you see it, read-only, in what she shares.
        val hers = store.checkinToJson(Library.task("h").copy(name = "Call the plumber", enabled = true)).toString()
        LinkProtocol.publish(FileFolder(dir), link.id, jess.side, key, 1, mapOf("h" to hers), emptyList(), mapOf("h" to hers))
        assertTrue("what she shares changed", links.sync())
        assertEquals(listOf("Call the plumber"), links.shared(links.all.single()).map { it.name })
        assertNull("it isn't added to your own list", store.checkin("h"))

        // Stop sharing: she reads it gone.
        store.updateCheckin("t") { it.copy(sharedWith = emptySet()) }
        links.sync()
        assertTrue(LinkProtocol.receive(FileFolder(dir), link.id, link.side, key, seq2, got2).second.isEmpty())
    }

    @Test
    fun joiningReadsTheInvite() {
        // Jess invited; you join the same folder.
        val jess = Peer()
        LinkProtocol.invite(FileFolder(dir), "link-j", LinkHello(jess.side, jess.name, jess.pub))
        val inv = LinkInvite('c', LinkInvites.fingerprint(jess.pub), LinkInvites.newToken())
        val link = links.join(dir.path, inv).first!!
        assertEquals("link-j", link.id)
        assertTrue(link.connected)
        assertEquals("Jess", link.peerName)
        val mine = LinkProtocol.hello(FileFolder(dir), link.side)!!
        assertTrue("it proves it had the invite", LinkInvites.proves(mine, inv.token, "link-j", Long.MAX_VALUE))
        assertEquals(Connections.JoinProblem.ALREADY_YOURS, links.join(dir.path, inv).second)
        assertEquals(Connections.JoinProblem.NOT_A_CONNECTION, links.join(File(dir, "empty").apply { mkdirs() }.path, inv).second)
        assertNotEquals(link.side, jess.side)
    }

    @Test
    fun pathsCantLeaveTheFolder() {
        val f = FileFolder(dir)
        for (bad in listOf("../x", "from-a/../../x", "a//b", "/abs", "a\\b", "..")) {
            assertTrue(bad, runCatching { f.read(bad) }.isFailure)
            assertTrue(bad, runCatching { f.write(bad, ByteArray(1)) }.isFailure)
        }
        // A hello claiming a side that isn't a plain id is ignored.
        File(dir, "from-x").mkdirs()
        File(dir, "from-x/hello.json").writeText("""{"side":"../../evil","name":"E","key":"k"}""")
        assertNull(LinkProtocol.otherHello(f, "me"))
        assertNull(LinkProtocol.hello(f, "../evil"))
    }

    @Test
    fun removingAConnectionStopsSharing() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        val link = links.invite(dir.path)
        store.updateCheckin("c") { it.copy(sharedWith = setOf(link.id)) }
        links.remove(link.id)
        assertTrue(links.all.isEmpty())
        assertTrue(store.checkin("c")!!.sharedWith.isEmpty())
    }
}

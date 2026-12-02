package dev.gist.checkin

import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Invites: joining a connection takes a code passed outside the folder (a QR code, or typed),
 * so only whoever saw it can join. The emulator's InvitesTest has your devices and the page.
 */
class InvitesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val links get() = phone.links
    private lateinit var dir: File
    private val f get() = FileFolder(dir)

    @Before
    fun setUp() {
        dir = tmp.newFolder("invites")
    }

    /** Someone joins [scope] as [side], proving [token] at [at]. */
    private fun hello(side: String, pub: String, token: ByteArray, scope: String, at: Long = phone.clock.now()) =
        LinkHello(side, side, pub, LinkInvites.proof(token, scope, side, pub, at), at)

    @Test
    fun codesRoundTripHoweverTheyreTyped() {
        val inv = LinkInvite('c', LinkInvites.fingerprint("key"), LinkInvites.newToken())
        assertTrue(inv.code, inv.code.matches(Regex("[A-Z2-7]{4}(-[A-Z2-7]{1,4})+")))
        assertTrue(inv.qr.startsWith("GIST:"))
        for (text in listOf(inv.code, inv.qr, inv.code.lowercase(), " " + inv.code.replace("-", " ") + " ", inv.code.replace("-", ""))) {
            val back = LinkInvite.parse(text)
            assertNotNull(text, back)
            assertEquals('c', back!!.kind)
            assertArrayEquals(inv.fingerprint, back.fingerprint)
            assertArrayEquals(inv.token, back.token)
        }
        assertEquals('d', LinkInvite.parse(LinkInvite('d', inv.fingerprint, inv.token).code)!!.kind)
        assertNull("too short", LinkInvite.parse(inv.code.dropLast(5)))
        assertNull("not one", LinkInvite.parse("hello there"))
        assertNull("another kind", LinkInvite.parse(LinkInvite('x', inv.fingerprint, inv.token).code))
    }

    @Test
    fun aProofNeedsTheTokenAndTime() {
        val token = LinkInvites.newToken()
        val pub = LinkCrypto.newKeyPair().first
        val h = hello("jess", pub, token, "link1", at = 1000)
        assertTrue(LinkInvites.proves(h, token, "link1", 2000))
        assertFalse("too late", LinkInvites.proves(h, token, "link1", 999))
        assertFalse("another token", LinkInvites.proves(h, LinkInvites.newToken(), "link1", 2000))
        assertFalse("another connection", LinkInvites.proves(h, token, "link2", 2000))
        assertFalse("someone else's key", LinkInvites.proves(h.copy(key = LinkCrypto.newKeyPair().first), token, "link1", 2000))
        assertFalse("no proof", LinkInvites.proves(h.copy(proof = null), token, "link1", 2000))
        assertFalse("a later time claimed", LinkInvites.proves(h.copy(joinedAt = 500), token, "link1", 2000))
    }

    @Test
    fun onlyTheOneWithTheInviteIsLetIn() {
        val link = links.invite(dir.path)
        val (inv, until) = links.invitation(link)!!
        assertEquals('c', inv.kind)
        assertTrue(until > phone.clock.now() + 14 * 60_000)
        assertArrayEquals("the same until it's used", inv.token, links.invitation(link)!!.first.token)
        assertArrayEquals(LinkInvites.fingerprint(link.publicKey), inv.fingerprint)
        assertFalse("the token never goes in the folder", dir.walkTopDown().filter { it.isFile }
            .any { it.readText(Charsets.ISO_8859_1).contains(java.util.Base64.getEncoder().encodeToString(inv.token)) })

        // Someone who saw only the folder: no proof, or a guessed token. Not let in.
        val eve = LinkCrypto.newKeyPair().first
        LinkProtocol.writeHello(f, LinkHello("eve", "Eve", eve))
        LinkProtocol.writeHello(f, hello("mallory", LinkCrypto.newKeyPair().first, LinkInvites.newToken(), link.id))
        links.sync()
        assertFalse(links.all.single().connected)

        // Jess, with the invite: let in, and the invite's used up.
        val jess = LinkCrypto.newKeyPair().first
        LinkProtocol.writeHello(f, hello("jess", jess, inv.token, link.id))
        links.sync()
        val l = links.all.single()
        assertTrue(l.connected)
        assertEquals("jess", l.peer)
        assertEquals(jess, l.peerKey)
        assertNull(l.inviteToken)
        assertNull("nothing more to show", links.invitation(l))

        // Later hellos don't change who it's with; a new name does show.
        LinkProtocol.writeHello(f, hello("jess2", LinkCrypto.newKeyPair().first, inv.token, link.id))
        LinkProtocol.rename(f, "jess", "Jess", jess)
        links.sync()
        assertEquals("jess", links.all.single().peer)
        assertEquals("Jess", links.all.single().peerName)
    }

    @Test
    fun anExpiredInviteIsntAcceptedButCanBeRenewed() {
        val then = phone.clock.now() - LinkInvites.VALID_MS - 60_000
        val link = links.invite(dir.path, now = then)
        val old = links.invitation(link, now = then)!!.first
        LinkProtocol.writeHello(f, hello("jess", LinkCrypto.newKeyPair().first, old.token, link.id))
        links.sync()
        assertFalse("too late", links.all.single().connected)
        // Shown again: a new invite.
        val (fresh, until) = links.invitation(links.all.single())!!
        assertFalse(fresh.token.contentEquals(old.token))
        assertTrue(until > phone.clock.now())
        LinkProtocol.writeHello(f, hello("jess", LinkCrypto.newKeyPair().first, fresh.token, link.id))
        links.sync()
        assertTrue(links.all.single().connected)
    }

    @Test
    fun joiningChecksTheInviteIsFromThatFolder() {
        val jess = LinkCrypto.newKeyPair().first
        LinkProtocol.invite(f, "link-j", LinkHello("jess", "Jess", jess))
        val wrong = LinkInvite('c', LinkInvites.fingerprint(LinkCrypto.newKeyPair().first), LinkInvites.newToken())
        val (none, problem) = links.join(dir.path, wrong)
        assertNull(none)
        assertEquals(Connections.JoinProblem.NOT_THEIR_INVITE, problem)
        assertTrue(links.all.isEmpty())
        assertEquals("no hello written", listOf("jess"), LinkProtocol.sides(f, ""))
    }

    @Test
    fun olderConnectionsStillLetInWhoeverJoins() {
        // Made before invites: no token kept, no proof needed.
        val link = links.invite(dir.path)
        val prefs = phone.db.prefs("", Connections.PREFS)
        val raw = prefs.getAll().entries.first { it.value is String && (it.value as String).contains(link.id) }
        val all = JSONArray(raw.value as String)
        for (i in 0 until all.length()) all.getJSONObject(i).apply { remove("inviteToken"); remove("inviteExpires"); remove("needsProof") }
        prefs.edit().putString(raw.key, all.toString()).commit()
        LinkProtocol.writeHello(f, LinkHello("jess", "Jess", LinkCrypto.newKeyPair().first))
        links.sync()
        assertTrue(links.all.single().connected)
    }

    @Test
    fun joiningFindsTheFolderTheInviteIsFor() {
        // Two people have invited this phone; their shared folders arrived under People.
        val people = File(dir, "People")
        val jess = LinkCrypto.newKeyPair()
        val sam = LinkCrypto.newKeyPair()
        LinkProtocol.invite(FileFolder(File(people, "Jess")), "link-j", LinkHello("jess", "Jess", jess.first))
        LinkProtocol.invite(FileFolder(File(people, "Sam's")), "link-s", LinkHello("sam", "Sam", sam.first))
        File(people, "Empty").mkdirs()
        val folders = people.listFiles()!!.map { it.path }
        val invite = LinkInvite('c', LinkInvites.fingerprint(sam.first), LinkInvites.newToken())
        val loc = links.findInvited(folders, invite)
        assertEquals("${people.path}/Sam's", loc)
        val (l, problem) = links.join(loc!!, invite)
        assertNull(problem)
        assertEquals("Sam", l!!.peerName)
        assertNull("already joined", links.findInvited(folders, invite))
        // Not there yet: nothing found (Gist waits for it).
        assertNull(links.findInvited(folders, LinkInvite('c', LinkInvites.fingerprint(LinkCrypto.newKeyPair().first), LinkInvites.newToken())))
    }
}

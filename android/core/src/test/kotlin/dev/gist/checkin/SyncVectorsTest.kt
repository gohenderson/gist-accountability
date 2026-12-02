package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/**
 * The shared sync test files (repo root shared/sync, made by make_vectors.py), the same ones
 * the iPhone app's SyncVectorsTests checks: keys, encryption, invite codes, previews and a
 * sample folder, so an iPhone and an Android phone read and write the same sync files. The
 * emulator's SyncVectorsTest has your devices' folder and automatic codes.
 */
class SyncVectorsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val files = File("../../shared/sync/files")
    private val v = JSONObject(File(files, "vectors.json").readText())

    private fun s(path: String): String {
        val parts = path.split(".")
        var o = v
        parts.dropLast(1).forEach { o = o.getJSONObject(it) }
        return o.getString(parts.last())
    }

    private fun obj(path: String): JSONObject = path.split(".").fold(v) { o, k -> o.getJSONObject(k) }

    private fun hex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun keysAgreeAndShowTheSameCode() {
        val k1 = LinkCrypto.sharedKey(s("a.private"), s("b.public"), s("link"))
        val k2 = LinkCrypto.sharedKey(s("b.private"), s("a.public"), s("link"))
        assertArrayEquals(hex(s("sharedKeyHex")), k1)
        assertArrayEquals(k1, k2)
        assertEquals(s("code"), LinkCrypto.code(s("a.public"), s("b.public")))
    }

    @Test
    fun sealsTheSameBytes() {
        val key = hex(s("sharedKeyHex"))
        val sealed = LinkCrypto.seal(key, s("seal.label"), s("seal.plain").toByteArray(), hex(s("seal.nonceHex")))
        assertEquals(s("seal.sealedBase64"), Base64.getEncoder().encodeToString(sealed))
        assertEquals(s("seal.plain"), String(LinkCrypto.open(key, s("seal.label"), Base64.getDecoder().decode(s("seal.sealedBase64")))!!))
        assertNull(LinkCrypto.open(key, "elsewhere", sealed))
    }

    @Test
    fun inviteCodesAndProofs() {
        val inv = LinkInvite('c', hex(s("invite.fingerprintHex")), hex(s("invite.tokenHex")))
        assertEquals(s("invite.code"), inv.code)
        assertEquals(s("invite.qr"), inv.qr)
        val back = LinkInvite.parse(s("invite.code").lowercase())!!
        assertArrayEquals(inv.token, back.token)
        assertArrayEquals(inv.fingerprint, LinkInvites.fingerprint(s("a.public")))
        assertEquals(s("proof.proof"), LinkInvites.proof(inv.token, s("proof.scope"), s("proof.side"), s("proof.publicKey"),
            v.getJSONObject("proof").getLong("joinedAt")))
    }

    @Test
    fun readsAFolderTheIPhoneWouldWrite() {
        val f = FileFolder(File(files, "folder").let { it.copyRecursively(tmp.newFolder("folder"), true); tmp.root.resolve("folder") })
        assertEquals(s("link"), LinkProtocol.linkId(f))
        val b = LinkProtocol.hello(f, "sideb")!!
        assertEquals("Jess", b.name)
        assertTrue(LinkInvites.proves(b, hex(s("invite.tokenHex")), s("link"), Long.MAX_VALUE))
        assertFalse(LinkInvites.proves(b, hex(s("invite.tokenHex")), s("link"), 0))
        assertEquals(1, LinkProtocol.readUpTo(f, "sideb", "sidea"))
        val (seq, items) = LinkProtocol.receive(f, s("link"), "sidea", hex(s("sharedKeyHex")), 0, emptyMap())
        assertEquals(2, seq)
        val expected = obj("folder.items")
        assertEquals(expected.keys().asSequence().toSet(), items.keys)
        items.forEach { (id, json) -> assertEquals(expected.getJSONObject(id).toString(), JSONObject(json).toString()) }
    }

    @Test
    fun previewsAndAnswers() {
        val token = hex(s("preview.tokenHex"))
        val p = ConnectPreview.decode(s("preview.encoded"))!!
        val sample = obj("preview").getJSONArray("sample").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(ConnectPreview(s("preview.name"), s("preview.device"), sample, obj("preview").getInt("count")), p)
        assertEquals(p, ConnectPreview.decode(p.encode()))
        assertEquals(p, Handshake.open(token, s("preview.sealed").toByteArray()))
        assertNull(Handshake.open(LinkInvites.newToken(), s("preview.sealed").toByteArray()))
        assertEquals(p, Handshake.open(token, Handshake.seal(token, p)))
        assertEquals(s("preview.declined"), String(Handshake.declineMark(token)))
    }

    @Test
    fun aPreviewShowsAFewCheckinsOnlyToYourDevices() {
        val all = (1..7).map { Checkin("c$it", "Check-in $it", enabled = it != 1) }
        val mine = ConnectPreview.of(" Alex ", "Pixel", all, 'd')
        assertEquals("Alex", mine.name)
        assertEquals("Pixel", mine.device)
        assertEquals(7, mine.count)
        assertEquals("the ones on first", "Check-in 2", mine.sample.first())
        assertTrue(mine.sample.size < 7)
        assertEquals(mine, ConnectPreview.decode(mine.encode()))
        val person = ConnectPreview.of("", "Pixel", all, 'c')
        assertNull("no name given", person.name)
        assertTrue("a person sees none of yours", person.sample.isEmpty())
    }
}

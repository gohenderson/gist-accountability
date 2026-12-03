package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * The shared test file for connections' keys, codes and previews (repo root
 * shared/core/vectors/links.json), the one the Go core checks too.
 */
class LinkVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/links.json").readText())

    private fun cases(name: String): List<JSONObject> = v.getJSONArray(name).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.also { assertTrue(name, it.isNotEmpty()) }
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    private fun preview(o: JSONObject?): ConnectPreview? = o?.let {
        ConnectPreview(
            name = if (it.isNull("name")) null else it.getString("name"),
            device = if (it.isNull("device")) null else it.getString("device"),
            sample = strings(it.getJSONArray("sample")),
            count = it.getInt("count"),
        )
    }

    @Test fun hkdf() = cases("hkdf").forEach {
        val out = LinkCrypto.hkdf(unhex(it.getString("secretHex")), unhex(it.getString("saltHex")),
            unhex(it.getString("infoHex")), it.getInt("length"))
        assertEquals(it.getString("outHex"), hex(out))
    }

    @Test fun pairCode() = cases("pairCode").forEach {
        assertEquals(it.getString("code"), LinkCrypto.code(it.getString("a"), it.getString("b")))
    }

    @Test fun base32() {
        cases("base32").forEach { assertEquals(it.getString("text"), LinkInvites.base32(unhex(it.getString("hex")))) }
        cases("unbase32").forEach {
            val got = LinkInvites.unbase32(it.getString("text"))
            if (it.isNull("hex")) assertNull(it.getString("text"), got)
            else assertEquals(it.getString("text"), it.getString("hex"), hex(got!!))
        }
    }

    @Test fun fingerprintAndProof() {
        cases("fingerprint").forEach { assertEquals(it.getString("hex"), hex(LinkInvites.fingerprint(it.getString("publicKey")))) }
        cases("proof").forEach {
            assertEquals(it.getString("proof"), LinkInvites.proof(unhex(it.getString("tokenHex")), it.getString("scope"),
                it.getString("side"), it.getString("publicKey"), it.getLong("joinedAt")))
        }
    }

    @Test fun invites() {
        cases("inviteCode").forEach {
            val inv = LinkInvite(it.getString("kind")[0], unhex(it.getString("fingerprintHex")), unhex(it.getString("tokenHex")))
            assertEquals(it.getString("code"), inv.code)
        }
        cases("parseInvite").forEach {
            val got = LinkInvite.parse(it.getString("text"))
            if (it.isNull("invite")) assertNull(it.getString("text"), got)
            else {
                val want = it.getJSONObject("invite")
                assertEquals(LinkInvite(want.getString("kind")[0], unhex(want.getString("fingerprintHex")),
                    unhex(want.getString("tokenHex"))), got)
            }
        }
    }

    @Test fun open() = cases("open").forEach {
        val got = LinkCrypto.open(unhex(it.getString("keyHex")), it.getString("label"),
            Base64.getDecoder().decode(it.getString("sealedBase64")))
        if (it.isNull("plain")) assertNull(got) else assertEquals(it.getString("plain"), String(got!!))
    }

    @Test fun answerFile() = cases("answerFile").forEach {
        assertEquals(it.getString("file"), Handshake.answerFile(it.getString("deviceId")))
    }

    @Test fun previews() {
        cases("decodePreview").forEach {
            assertEquals(it.getString("text"), preview(it.optJSONObject("preview")), ConnectPreview.decode(it.getString("text")))
        }
        cases("openPreview").forEach {
            assertEquals(preview(it.optJSONObject("preview")),
                Handshake.open(unhex(it.getString("tokenHex")), it.getString("sealed").toByteArray()))
        }
        cases("declineMark").forEach {
            assertArrayEquals(it.getString("mark").toByteArray(), Handshake.declineMark(unhex(it.getString("tokenHex"))))
        }
    }

    @Test fun invitesCompareByContent() {
        val a = LinkInvite('c', ByteArray(10) { 1 }, ByteArray(10) { 2 })
        assertEquals(a, LinkInvite('c', ByteArray(10) { 1 }, ByteArray(10) { 2 }))
        assertEquals(a.hashCode(), LinkInvite('c', ByteArray(10) { 1 }, ByteArray(10) { 2 }).hashCode())
        assertTrue(a != LinkInvite('d', ByteArray(10) { 1 }, ByteArray(10) { 2 }))
    }
}

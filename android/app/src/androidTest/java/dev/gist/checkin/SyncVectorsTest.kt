package dev.gist.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

/**
 * The shared sync test files (repo root shared/sync, made by make_vectors.py), the same ones
 * the iPhone app's SyncVectorsTests checks: keys, encryption, invite codes and a sample
 * folder, so an iPhone and an Android phone read and write the same sync files. Here: your
 * devices' folder and automatic codes; the rest is tested on the JVM (core's SyncVectorsTest).
 */
@RunWith(AndroidJUnit4::class)
class SyncVectorsTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val v = JSONObject(assets.open("vectors.json").bufferedReader().use { it.readText() })

    private fun s(path: String): String {
        val parts = path.split(".")
        var o = v
        parts.dropLast(1).forEach { o = o.getJSONObject(it) }
        return o.getString(parts.last())
    }

    private fun hex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** The sample folder, copied out of the test's assets. */
    private fun folder(name: String = "folder"): File {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "sync-${System.nanoTime()}")
        fun copy(asset: String, to: File) {
            val names = assets.list(asset) ?: emptyArray()
            if (names.isEmpty()) {
                to.parentFile?.mkdirs()
                assets.open(asset).use { input -> to.outputStream().use { input.copyTo(it) } }
            } else {
                names.forEach { copy("$asset/$it", File(to, it)) }
            }
        }
        copy(name, dir)
        return dir
    }

    private fun obj(path: String): JSONObject = path.split(".").fold(v) { o, k -> o.getJSONObject(k) }

    @Test
    fun readsAMyDevicesFolderTheIPhoneWouldWrite() {
        val dir = folder("devices")
        try {
            val f = FileFolder(dir)
            val group = s("devices.group")
            assertEquals(group, Devices.groupOf(f))
            val inv = LinkInvite('d', hex(s("devices.invite.fingerprintHex")), hex(s("devices.invite.tokenHex")))
            assertEquals(s("devices.invite.code"), inv.code)
            assertEquals(s("devices.invite.qr"), inv.qr)
            assertArrayEquals(inv.fingerprint, LinkInvites.fingerprint(s("a.public")))
            val b = LinkProtocol.hello(f, "sideb")!!
            assertEquals(s("devices.proof"), b.proof)
            assertTrue(LinkInvites.proves(b, inv.token, group, Long.MAX_VALUE))
            // A let B in: the group key, sealed for B.
            val pair = LinkCrypto.sharedKey(s("b.private"), s("a.public"), group)
            val name = "from-sidea/key-sideb.gist"
            val body = JSONObject(String(LinkCrypto.open(pair, "$group/$name", f.read(name)!!)!!))
            assertArrayEquals(hex(s("devices.groupKeyHex")), Base64.getDecoder().decode(body.getString("key")))
            assertEquals(0, body.getInt("epoch"))
            val (seq, items) = LinkProtocol.receive(f, group, "sidea", hex(s("devices.groupKeyHex")), 0, emptyMap())
            assertEquals(1, seq)
            val expected = obj("devices.items")
            assertEquals(expected.keys().asSequence().toSet(), items.keys)
            items.forEach { (id, json) -> assertEquals(expected.getJSONObject(id).toString(), JSONObject(json).toString()) }
            // A's preview for whoever has the code.
            assertEquals(s("preview.device"), Handshake.preview(f, inv.token)!!.device)
            assertNull("another code's", Handshake.preview(f, hex(s("invite.tokenHex"))))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun automaticCodes() {
        val d = EasyConnect.Code.parse(s("easy.devicesQr"))!!
        assertEquals(s("devices.invite.code"), d.invite.code)
        assertEquals(s("easy.deviceId"), d.deviceId)
        assertEquals(s("easy.devicesFolderId"), d.folderId)
        assertNull(d.name)
        assertEquals(s("easy.devicesQr"), d.qr)
        val c = EasyConnect.Code.parse(s("easy.personQr"))!!
        assertEquals('c', c.invite.kind)
        assertEquals(s("easy.personName"), c.name)
        assertEquals(s("easy.linkFolderId"), c.folderId)
        assertEquals(s("easy.personQr"), c.qr)
        assertNull("a manual code", EasyConnect.Code.parse(s("invite.qr")))
        assertEquals(s("easy.tag"), EasyConnect.tag(hex(s("devices.invite.tokenHex"))))
        assertEquals(s("easy.setupId"), EasyConnect.setupId(s("easy.tag")))
        assertEquals(s("easy.devicesFolderId"), EasyConnect.folderId(s("devices.group")))
        assertEquals(s("easy.linkFolderId"), EasyConnect.linkFolderId(s("link")))
        assertEquals(s("easy.answerFile"), Handshake.answerFile(s("easy.deviceId")))
    }

}

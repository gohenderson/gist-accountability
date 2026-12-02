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
 * the iPhone app's SyncVectorsTests checks. Here: automatic connections' codes; keys,
 * encryption, invites, previews and the sample folders are tested on the JVM (core's
 * SyncVectorsTest).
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

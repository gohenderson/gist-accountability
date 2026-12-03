package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for automatic connection codes, Gist folder names and ids (repo root
 * shared/core/vectors/codes.json), the one the Go core checks too.
 */
class CodeVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/codes.json").readText())

    private fun cases(name: String): List<JSONObject> = v.getJSONArray(name).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.also { assertTrue(name, it.isNotEmpty()) }
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun code(o: JSONObject) = EasyConnect.Code(
        LinkInvite(o.getString("kind")[0], unhex(o.getString("fingerprintHex")), unhex(o.getString("tokenHex"))),
        o.getString("deviceId"), o.getString("folderId"), if (o.isNull("name")) null else o.getString("name"))

    @Test fun qr() = cases("qr").forEach { assertEquals(it.getString("qr"), code(it.getJSONObject("code")).qr) }

    @Test fun parseCode() = cases("parseCode").forEach {
        val got = EasyConnect.Code.parse(it.getString("text"))
        if (it.isNull("code")) assertNull(it.getString("text"), got)
        else assertEquals(it.getString("text"), code(it.getJSONObject("code")), got)
    }

    @Test fun deviceId() = cases("deviceId").forEach {
        assertEquals(it.getString("raw"), if (it.isNull("id")) null else it.getString("id"), EasyConnect.Code.deviceId(it.getString("raw")))
    }

    @Test fun names() {
        cases("tag").forEach { assertEquals(it.getString("tag"), EasyConnect.tag(unhex(it.getString("tokenHex")))) }
        cases("folderId").forEach { assertEquals(it.getString("folderId"), EasyConnect.folderId(it.getString("id"))) }
        cases("linkFolderId").forEach { assertEquals(it.getString("folderId"), EasyConnect.linkFolderId(it.getString("id"))) }
        cases("setupId").forEach { assertEquals(it.getString("setupId"), EasyConnect.setupId(it.getString("tag"))) }
        cases("devicesLabel").forEach { assertEquals(it.getString("label"), EasyConnect.devicesLabel(it.getString("profile"))) }
    }

    @Test fun gistFolder() {
        cases("folderCode").forEach { assertEquals(it.getString("code"), GistFolder.code(it.getString("id"), it.getInt("length"))) }
        cases("safeName").forEach { assertEquals(it.getString("name"), it.getString("safe"), GistFolder.safeName(it.getString("name"))) }
        cases("folderName").forEach {
            val taken = it.getJSONArray("taken").let { a -> (0 until a.length()).map { i -> a.getString(i) } }
            assertEquals(it.getString("folder"), GistFolder.nameFor(it.getString("id"), it.getString("name"), taken))
        }
    }

    @Test fun ids() = repeat(20) { assertTrue(Ids.ID.matches(Ids.newId())) }
}

package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for a check-in's stored form (repo root shared/core/vectors/models.json:
 * the sample backups' check-ins, older forms and odd values), the one the Go core checks too.
 * The Kotlin core is the reference: reading each input and writing it back must give the
 * file's canonical form.
 */
class ModelVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/models.json").readText())

    private fun list(name: String): List<JSONObject> = v.getJSONArray(name).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.also { assertTrue(name, it.isNotEmpty()) }
    }

    @Test fun everyFormReadsAsTheFileSays() = list("cases").forEach {
        val input = it.getJSONObject("input")
        val text = input.toString()
        val c = Store.parseCheckin(input)
        val mine = Store.checkinJson(c)
        assertTrue("${it.getString("about")}:\n mine ${mine}\n file ${it.get("canonical")}",
            JsonTrees.same(mine, it.getJSONObject("canonical"), text))
        // The canonical form reads back as itself.
        assertTrue(it.getString("about"), JsonTrees.same(Store.checkinJson(Store.parseCheckin(JSONObject(mine.toString()))), mine))
    }

    @Test fun unreadableCheckinsAreRefused() = list("errors").forEach {
        val failed = runCatching { Store.parseCheckin(JSONObject(it.get("input").toString())) }.isFailure
        assertTrue(it.getString("about"), failed)
    }

    @Test fun jsonTreesCompareValues() {
        assertTrue(JsonTrees.same(JSONObject("""{"a":1,"b":[2.0,"x"]}"""), JSONObject("""{"b":[2,"x"],"a":1.0}""")))
        assertFalse(JsonTrees.same(JSONObject("""{"a":1}"""), JSONObject("""{"a":1,"b":null}""")))
        assertFalse(JsonTrees.same(JSONArray("[1,2]"), JSONArray("[2,1]")))
        // Made-up ids match each other; ids from the input must match exactly.
        assertTrue(JsonTrees.same(JSONObject("""{"id":"1a2b3c4d"}"""), JSONObject("""{"id":"*"}"""), """{"steps":[{}]}"""))
        assertFalse(JsonTrees.same(JSONObject("""{"id":"m1"}"""), JSONObject("""{"id":"*"}"""), """{"id":"m1"}"""))
    }
}

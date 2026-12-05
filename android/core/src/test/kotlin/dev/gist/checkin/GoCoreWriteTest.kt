package dev.gist.checkin

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calls that write ([GoCore.pickWrite]): savepoints, comparing rows, keeping one core's writes. */
class GoCoreWriteTest {
    private val differences = mutableListOf<GoCore.Difference>()
    private val db = GistDb(JdbcSql.open())
    private val comments = Comments(db, "", { "Me" }, Clock { 0 }, newId = { "n1" })

    /** A Go core that adds a comment as asked, with its own [text] if given, or fails after writing. */
    private class FakeGo(val text: String? = null, val fail: Boolean = false) : GoCoreCalls {
        var calls = 0
        override fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean) = ""
        override fun lastDays(n: Int, today: String) = emptyList<String>()
        override fun run(tx: SqlTx, request: String): String {
            calls++
            val a = JSONObject(request).getJSONObject("args")
            val c = JSONObject().put("id", a.getString("id")).put("thread", a.getString("thread")).put("text", text ?: a.getString("text").trim())
                .put("name", a.getString("name")).put("mine", true).put("via", "").put("at", a.getLong("now"))
                .put("updatedAt", a.getLong("now")).put("deleted", false).put("gotAt", a.getLong("now"))
            tx.insert("comment", mapOf("profile_id" to "", "id" to c.getString("id"), "thread" to c.getString("thread"), "text" to c.getString("text"),
                "author_name" to "Me", "mine" to 1, "via" to "", "created_at" to a.getLong("now"), "updated_at" to a.getLong("now"),
                "deleted" to 0, "got_at" to a.getLong("now")), replace = true)
            if (fail) throw IllegalStateException("boom")
            return c.toString()
        }
    }

    private fun install(go: GoCoreCalls, use: GoCore.Use) {
        GoCore.go = go
        GoCore.default = use
        GoCore.uses = emptyMap()
        GoCore.onDifference = { differences += it }
    }

    @After fun reset() {
        GoCore.go = null
        GoCore.default = GoCore.Use.KOTLIN
        GoCore.onDifference = {}
    }

    private fun texts() = db.sql.query("SELECT text FROM comment").map { it.str("text") }

    @Test fun bothCoresWritingTheSameIsNoDifference() {
        val go = FakeGo()
        install(go, GoCore.Use.BOTH)
        assertEquals("Hi", comments.add("t", " Hi ", now = 5)?.text)
        assertEquals(1, go.calls)
        assertEquals(listOf("Hi"), texts())
        assertTrue(differences.toString(), differences.isEmpty())
    }

    @Test fun differentRowsAreReportedAndKotlinsAreKept() {
        install(FakeGo(text = "Hi"), GoCore.Use.BOTH)
        comments.add("t", "Hello", now = 5)
        assertEquals(listOf("Hello"), texts())
        assertEquals(1, differences.size)
        assertEquals(GoCore.COMMENTS, differences[0].piece)
    }

    @Test fun aGoFailureUndoesItsWritesInBoth() {
        install(FakeGo(fail = true), GoCore.Use.BOTH)
        comments.add("t", "Hello", now = 5)
        assertEquals(listOf("Hello"), texts())
        assertTrue(differences.single().go.startsWith("failed"))
    }

    @Test fun withGoAloneGoWrites() {
        install(FakeGo(text = "From Go"), GoCore.Use.GO)
        assertEquals("From Go", comments.add("t", "Hello", now = 5)?.text)
        assertEquals(listOf("From Go"), texts())
    }

    @Test fun withGoAloneAFailureFallsBackToKotlinWithNothingLeftBehind() {
        install(FakeGo(text = "From Go", fail = true), GoCore.Use.GO)
        assertEquals("Hello", comments.add("t", "Hello", now = 5)?.text)
        assertEquals(listOf("Hello"), texts())
        assertEquals(1, differences.size)
    }
}

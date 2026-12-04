package dev.gist.checkin

import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Go core's way into the database ([SqlBridge]), over the core tests' SQLite. */
class SqlBridgeTest {
    private val sql = JdbcSql.open()

    private val big = (1L shl 53) + 1

    @Test fun valuesGoInAndComeBackWithTheirTypes() = sql.tx { w ->
        val b = SqlBridge(w)
        b.exec("CREATE TABLE t (id INTEGER PRIMARY KEY, v)", "[]")
        val values = """[null, "", {"blob":"AAH/"}, $big, {"real":-0.5}, {"real":2.0}, "é😀", 9223372036854775807]"""
        val stmts = JSONArray((0 until JSONArray(values).length()).map { i ->
            org.json.JSONObject().put("sql", "INSERT INTO t (id, v) VALUES (?, ?)")
                .put("args", JSONArray().put(i + 1).put(JSONArray(values).get(i)))
        })
        assertEquals(8L, b.batch(stmts.toString()))
        val rows = JSONArray(b.query("SELECT v FROM t ORDER BY id", "[]"))
        val back = (0 until rows.length()).map { SqlBridge.value(rows.getJSONObject(it).opt("v")) }
        val want = SqlBridge.decode(values)
        assertEquals(want.size, back.size)
        want.zip(back).forEach { (a, b2) ->
            if (a is ByteArray) assertArrayEquals(a, b2 as ByteArray) else assertEquals(a, b2)
        }
        // Query arguments keep their types: a blob and a large number find their rows.
        assertEquals(1L, SqlBridge.value(JSONArray(b.query("SELECT count(*) AS n FROM t WHERE v = ?", """[{"blob":"AAH/"}]""")).getJSONObject(0).get("n")))
        assertEquals(1L, SqlBridge.value(JSONArray(b.query("SELECT count(*) AS n FROM t WHERE v = ?", "[$big]")).getJSONObject(0).get("n")))
        assertEquals(3L, b.exec("UPDATE t SET v = v WHERE id <= ?", "[3]"))
    }

    @Test fun savepointsWorkThroughExec() = sql.tx { w ->
        val b = SqlBridge(w)
        b.exec("CREATE TABLE u (name TEXT UNIQUE)", "[]")
        b.exec("INSERT INTO u VALUES (?)", """["one"]""")
        b.exec("SAVEPOINT s", "[]")
        b.exec("INSERT INTO u VALUES (?)", """["two"]""")
        val e = runCatching { b.exec("INSERT INTO u VALUES (?)", """["one"]""") }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().lowercase().contains("constraint"))
        b.exec("ROLLBACK TO s", "[]")
        b.exec("RELEASE s", "[]")
        assertEquals("""[{"name":"one"}]""", b.query("SELECT name FROM u", "[]"))
    }

    @Test fun encodingAndDecodingAgree() {
        assertEquals("""{"real":0.25}""", SqlBridge.encode(0.25).toString())
        assertEquals(7L, SqlBridge.encode(7))
        assertEquals(listOf(null, 7L, 1.5, "x"), SqlBridge.decode("""[null, 7, 1.5, "x"]"""))
        assertTrue(runCatching { SqlBridge.decode("""[{"what":1}]""") }.isFailure)
    }
}

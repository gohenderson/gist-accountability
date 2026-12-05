package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Comments in the Go core on the phone (G2): the shared test file (shared/core/vectors/
 * comments.json) through the Go core on Android's SQLite, and Gist's own comments in debug
 * builds, where both cores write and their rows are compared.
 */
@RunWith(AndroidJUnit4::class)
class GoCommentsTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        TestEnv.reset(emptyList())
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    private fun vectors() = JSONObject(TestEnv.instrumentation.context.assets.open("comments.json").bufferedReader().readText())

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    @Test fun theSharedFileThroughTheGoCore() {
        val cases = vectors().getJSONArray("cases").objects()
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val about = c.getString("about")
            val db = SQLiteDatabase.create(null)
            try {
                (GistDb.COMMENTS + GistDb.EFFECTS).forEach { db.execSQL(it) }
                c.getJSONArray("comments").objects().forEach { r ->
                    db.execSQL("INSERT INTO comment (profile_id, id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any?>(r.getString("profile"), r.getString("id"), r.getString("thread"), r.getString("text"), r.getString("name"),
                            if (r.getBoolean("mine")) 1 else 0, r.getString("via"), r.getLong("at"), r.getLong("updatedAt"),
                            if (r.getBoolean("deleted")) 1 else 0, r.getLong("gotAt")))
                }
                c.getJSONArray("effects").objects().forEach { e ->
                    db.execSQL("INSERT INTO pending_effect (profile_id, kind, key, seq, payload, created_at, failures) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any?>(e.getString("profile"), e.getString("kind"), e.getString("key"), e.getLong("seq"), e.getString("payload"),
                            e.getLong("createdAt"), e.getLong("failures")))
                }
                db.beginTransaction()
                val answer = try {
                    Gistcore.run(GoSql(AndroidSqlTx(db)), c.getJSONObject("request").toString()).also { db.setTransactionSuccessful() }
                } finally {
                    db.endTransaction()
                }
                val want = c.get("answer")
                val got: Any = when (want) {
                    is JSONObject -> JSONObject(answer)
                    is JSONArray -> JSONArray(answer)
                    else -> JSONArray("[$answer]").get(0)
                }
                assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(got, want, c.toString()))
                val comments = JSONArray()
                AndroidSqlTx(db).queryTyped("SELECT * FROM comment ORDER BY profile_id, id").forEach { r ->
                    comments.put(JSONObject().put("profile", r.str("profile_id")).put("id", r.str("id")).put("thread", r.str("thread"))
                        .put("text", r.str("text")).put("name", r.str("author_name")).put("mine", r.bool("mine")).put("via", r.str("via"))
                        .put("at", r.long("created_at")).put("updatedAt", r.long("updated_at")).put("deleted", r.bool("deleted"))
                        .put("gotAt", r.long("got_at")))
                }
                assertTrue("$about: comments after\n $comments\n file ${c.get("commentsAfter")}",
                    JsonTrees.same(comments, c.getJSONArray("commentsAfter"), c.toString()))
                val effects = AndroidSqlTx(db).queryTyped("SELECT * FROM pending_effect ORDER BY profile_id, kind, key")
                val file = c.getJSONArray("effectsAfter").objects()
                assertEquals(about, file.size, effects.size)
                effects.zip(file).forEach { (r, f) ->
                    assertEquals(about, listOf(f.getString("profile"), f.getString("kind"), f.getString("key"), f.getLong("seq"), f.getLong("createdAt"), f.getLong("failures")),
                        listOf(r.str("profile_id"), r.str("kind"), r.str("key"), r.long("seq"), r.long("created_at"), r.long("failures")))
                    assertTrue(about, JsonTrees.same(JSONObject(r.str("payload")), JSONObject(f.getString("payload"))))
                }
            } finally {
                db.close()
            }
        }
    }

    /** Debug builds: every comment call on gist.db runs in both cores, with no differences. */
    @Test fun gistsCommentsMatchInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.COMMENTS))
        val comments = Comments(ctx)
        assertEquals(null, comments.add("t1", "  "))
        val c = comments.add("t1", "  First  ")!!
        assertEquals("First", c.text)
        assertTrue(comments.edit(c.id, "Changed"))
        assertTrue(comments.delete(c.id))
        assertEquals(1, comments.restore("t2", JSONArray().put(JSONObject().put("id", "x").put("text", "Kept").put("at", 5)), keepIds = false))
        val news = comments.takeDeviceItems(mapOf("k:z" to JSONObject().put("id", "z").put("thread", "t1").put("text", "From Jess")
            .put("name", "Jess").put("mine", false).put("at", 9).toString()))
        assertEquals(listOf("z"), news?.map { it.id })
        assertEquals(1, Effects.pending(Db.get(ctx).core, Profiles.of(ctx)).size)
        assertEquals(listOf("t1", "t2"), comments.all().map { it.thread }.distinct().sorted())
        assertEquals(emptyList<Any>(), GoCoreLog.differences(ctx).map { it.toString() })
    }
}

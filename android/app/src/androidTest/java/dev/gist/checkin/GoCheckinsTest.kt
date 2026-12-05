package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Check-ins, the waiting list and deletions in the Go core on the phone (G2.3): the shared test
 * file (shared/core/vectors/checkins.json) through the Go core on Android's SQLite, and Gist's
 * own calls in debug builds, where both cores write and their rows are compared.
 */
@RunWith(AndroidJUnit4::class)
class GoCheckinsTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        TestEnv.reset(emptyList())
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    private fun run(db: SQLiteDatabase, request: JSONObject): String {
        db.beginTransaction()
        try {
            return Gistcore.run(GoSql(AndroidSqlTx(db)), request.toString()).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    @Test fun theSharedFileThroughTheGoCore() {
        val v = JSONObject(TestEnv.instrumentation.context.assets.open("checkins.json").bufferedReader().readText())
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 10)
        for (c in cases) {
            val about = c.getString("about")
            val db = SQLiteDatabase.create(null)
            try {
                db.execSQL("PRAGMA foreign_keys = ON")
                GistDb.SCHEMA.forEach { db.execSQL(it) }
                val byProfile = c.getJSONObject("checkins")
                byProfile.keys().asSequence().sorted().forEach { p ->
                    run(db, JSONObject().put("call", "checkins.write").put("args", JSONObject().put("profile", p).put("checkins", byProfile.getJSONArray(p)).put("gone", JSONArray())))
                }
                val pending = c.getJSONArray("pending").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                pending.groupBy { it.getString("profile") }.forEach { (p, l) ->
                    run(db, JSONObject().put("call", "pending.write").put("args", JSONObject().put("profile", p).put("pending", JSONArray(l.map { JSONObject(it.toString()).apply { remove("profile") } }))))
                }
                c.getJSONArray("deleted").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        db.execSQL("INSERT INTO deleted_item (profile_id, item_id, deleted_at) VALUES (?, ?, ?)", arrayOf<Any?>(it.getString("profile"), it.getString("id"), it.getLong("at")))
                    }
                }
                c.getJSONArray("settings").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        db.execSQL("INSERT INTO setting (profile_id, ns, key, type, value) VALUES (?, ?, ?, ?, ?)",
                            arrayOf<Any?>(it.getString("profile"), it.getString("ns"), it.getString("key"), it.getString("type"), if (it.isNull("value")) null else it.getString("value")))
                    }
                }
                c.getJSONArray("comments").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        db.execSQL("INSERT INTO comment (profile_id, id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at) VALUES (?, ?, ?, '', '', 0, '', 0, 0, 0, 0)",
                            arrayOf<Any?>(it.getString("profile"), it.getString("id"), it.getString("thread")))
                    }
                }
                var answer: String? = null
                try {
                    answer = run(db, c.getJSONObject("request"))
                } catch (e: Exception) {
                    assertTrue("$about: ${e.message}", c.optString("error").isNotEmpty() && e.message!!.startsWith(c.getString("error")))
                }
                if (c.optString("error").isEmpty()) {
                    val want = c.get("answer")
                    val got: Any = when (want) {
                        is JSONObject -> JSONObject(answer!!)
                        is JSONArray -> JSONArray(answer!!)
                        else -> JSONArray("[$answer]").get(0)
                    }
                    assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(got, want, c.toString()))
                }
                val file = c.getJSONObject("tablesAfter")
                val order = mapOf("checkin" to "profile_id, id", "checkin_trigger" to "profile_id, checkin_id, position",
                    "step" to "profile_id, checkin_id, position", "question" to "profile_id, checkin_id, step_position, position",
                    "checkin_share" to "profile_id, checkin_id, connection_id", "pending" to "profile_id, seq",
                    "deleted_item" to "profile_id, item_id", "setting" to "profile_id, ns, key", "comment" to "profile_id, id")
                order.forEach { (t, o) ->
                    val cols = if (t == "comment") "profile_id, id, thread" else "*"
                    val rows = JSONArray().apply {
                        AndroidSqlTx(db).queryTyped("SELECT $cols FROM $t ORDER BY $o").forEach { r ->
                            put(JSONObject().apply { r.entries().forEach { (k, x) -> put(k, x ?: JSONObject.NULL) } })
                        }
                    }
                    assertTrue("$about: $t after\n $rows\n file ${file.get(t)}", JsonTrees.same(rows, file.get(t), c.toString()))
                }
            } finally {
                db.close()
            }
        }
    }

    /** Debug builds: Gist's settings run in both cores, with no differences. */
    @Test fun gistsSettingsMatchInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.SETTINGS))
        val core = Db.get(ctx).core
        val prefs = core.prefs(Profiles.of(ctx), "go-test")
        prefs.edit().clear().putInt("i", 3).putLong("l", 1L shl 40).putBoolean("b", true).putFloat("f", 0.5f)
            .putString("s", "a/b").putStringSet("set", setOf("z", "A/B")).commit()
        prefs.edit().remove("i").putInt("i2", 7).commit()
        core.clearCaches()
        assertEquals(mapOf("l" to (1L shl 40), "b" to true, "f" to 0.5f, "s" to "a/b", "set" to setOf("A/B", "z"), "i2" to 7), prefs.getAll())
        prefs.edit().clear().commit()
        val diffs = GoCoreLog.differences(ctx)
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }

    /** Debug builds: Gist's own check-in calls run in both cores, with no differences. */
    @Test fun gistsCheckinsMatchInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.CHECKINS))
        val store = Store(ctx)
        val morning = Checkin("m1", "Morning", times = listOf(AlarmTime(7, 0), AlarmTime(21, 30)), category = "Routine",
            steps = listOf(StepConfig("s1", Steps.QUESTIONS, questions = listOf(Question("q1", "Water?", true)))))
        val task = Checkin("t1", "Call mum", task = true, enabled = false, soundUri = Checkin.SILENT)
        store.checkins = listOf(morning, task)
        store.tracking = true
        store.updateCheckin("m1") { it.copy(name = "Morning, earlier", soundUri = Checkin.QUIET) }
        store.checkins = store.checkins.reversed()
        store.addPending(Pending("m1", "2026-12-01", "07:00"))
        store.addPending(Pending("t1", "2026-12-01", "12:00", practice = true))
        store.removePending(Pending("m1", "2026-12-01", "07:00"))
        store.checkins = store.checkins.filter { it.id != "t1" }
        assertEquals(listOf("m1"), store.checkins.map { it.id })
        assertTrue("t1" in store.deleted)
        Db.get(ctx).core.clearCaches() // read back from the database, through both cores
        assertEquals("Morning, earlier", store.checkin("m1")?.name)
        assertEquals(1, store.pending.size)
        val diffs = GoCoreLog.differences(ctx)
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }
}

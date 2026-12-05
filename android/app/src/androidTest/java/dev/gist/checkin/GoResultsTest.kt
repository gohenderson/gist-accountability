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
 * Check-in results in the Go core on the phone (G2.2): the shared test file (shared/core/
 * vectors/results.json) through the Go core on Android's SQLite, and Gist's own results in
 * debug builds, where both cores write and their rows are compared.
 */
@RunWith(AndroidJUnit4::class)
class GoResultsTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        TestEnv.reset(emptyList())
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private val slotCols = listOf("profile" to "profile_id", "checkinId" to "checkin_id", "day" to "day", "time" to "time",
        "status" to "status", "early" to "early", "soft" to "soft", "rangAt" to "rang_at", "tookStart" to "took_start_s",
        "tookSteps" to "took_steps_s", "changedAt" to "changed_at", "extra" to "extra")
    private val answerCols = listOf("profile" to "profile_id", "checkinId" to "checkin_id", "day" to "day", "time" to "time",
        "question" to "question_id", "yesNo" to "yes_no", "value" to "value")

    private fun insert(db: SQLiteDatabase, table: String, cols: List<Pair<String, String>>, r: JSONObject) {
        db.execSQL("INSERT INTO $table (${cols.joinToString { it.second }}) VALUES (${cols.joinToString { "?" }})",
            cols.map { (k, _) -> r.opt(k).takeIf { it != JSONObject.NULL } }.toTypedArray())
    }

    private fun read(db: SQLiteDatabase, sql: String, cols: List<Pair<String, String>>) = JSONArray().apply {
        AndroidSqlTx(db).queryTyped(sql).forEach { r ->
            put(JSONObject().apply {
                cols.forEach { (k, col) ->
                    val v: Any? = r.entries()[col]
                    put(k, if (col == "extra" && v is String) JSONObject(v) else v ?: JSONObject.NULL)
                }
            })
        }
    }

    private fun extrasParsed(a: JSONArray) = JSONArray().apply {
        a.objects().forEach { o -> val r = JSONObject(o.toString()); (r.opt("extra") as? String)?.let { r.put("extra", JSONObject(it)) }; put(r) }
    }

    @Test fun theSharedFileThroughTheGoCore() {
        val v = JSONObject(TestEnv.instrumentation.context.assets.open("results.json").bufferedReader().readText())
        val cases = v.getJSONArray("cases").objects()
        assertTrue(cases.size >= 15)
        for (c in cases) {
            val about = c.getString("about")
            val db = SQLiteDatabase.create(null)
            try {
                db.execSQL("PRAGMA foreign_keys = ON")
                GistDb.SCHEMA.filter { it.contains("slot_result") || it.contains("TABLE answer") }.forEach { db.execSQL(it) }
                c.getJSONArray("slots").objects().forEach { insert(db, "slot_result", slotCols, it) }
                c.getJSONArray("answers").objects().forEach { insert(db, "answer", answerCols, it) }
                db.beginTransaction()
                var answer: String? = null
                try {
                    answer = Gistcore.run(GoSql(AndroidSqlTx(db)), c.getJSONObject("request").toString())
                    db.setTransactionSuccessful()
                } catch (e: Exception) {
                    assertTrue("$about: ${e.message}", c.optString("error").isNotEmpty() && e.message!!.startsWith(c.getString("error")))
                } finally {
                    db.endTransaction()
                }
                if (c.optString("error").isNotEmpty()) assertEquals("$about: should be refused", null, answer)
                else {
                    val want = c.get("answer")
                    val got: Any = if (want is JSONObject) JSONObject(answer!!) else JSONArray("[$answer]").get(0)
                    assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(got, want, c.toString()))
                }
                val slots = read(db, "SELECT * FROM slot_result ORDER BY profile_id, checkin_id, day, time", slotCols)
                assertTrue("$about: slots after\n $slots\n file ${c.get("slotsAfter")}",
                    JsonTrees.same(slots, extrasParsed(c.getJSONArray("slotsAfter")), c.toString()))
                val answers = read(db, "SELECT * FROM answer ORDER BY profile_id, checkin_id, day, time, question_id", answerCols)
                assertTrue("$about: answers after\n $answers\n file ${c.get("answersAfter")}",
                    JsonTrees.same(answers, c.getJSONArray("answersAfter"), c.toString()))
            } finally {
                db.close()
            }
        }
    }

    /** Debug builds: Gist's own result calls run in both cores, with no differences. */
    @Test fun gistsResultsMatchInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.RESULTS))
        val store = Store(ctx)
        store.checkins = listOf(Checkin("c1", "Weigh in", times = listOf(AlarmTime(7, 0))))
        store.markRang("2026-12-01", "c1", "07:00", at = 5_000)
        store.markRang("2026-12-01", "c1", "07:00", at = 6_000) // already rung: unchanged
        store.saveAnswers("2026-12-01", "c1", "07:00", mapOf("q1" to true), values = mapOf("w" to "182.40", "note" to "ok"), took = Took(3, 40))
        store.saveAnswers("2026-12-01", "c1", "07:00", mapOf("q2" to false))
        store.markSkipped("2026-12-02", "c1", "07:00")
        store.clearResult("2026-12-02", "c1", "07:00")
        store.markDone("2026-12-03", "c1", "07:00", early = true)
        val history = store.historyJson("c1")
        store.putHistory("c1", history, merge = false)
        store.putSlotsJson(listOf(Pending("c1", "2026-12-04", "07:00") to JSONObject().put("s", "done").put("a", JSONObject()).put("early", false).put("mood", "good")))
        val r = store.result("2026-12-01", "c1", "07:00")!!
        assertEquals(mapOf("q1" to true, "q2" to false), r.answers)
        assertEquals("182.40", r.values["w"])
        assertEquals(setOf("2026-12-01", "2026-12-03", "2026-12-04"), store.allResults("c1", includeSoft = true).keys)
        assertTrue(store.entriesJson().has("2026-12-04"))
        store.deleteHistory("c1")
        assertTrue(store.historyJson("c1").length() == 0)
        val diffs = GoCoreLog.differences(ctx)
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }
}

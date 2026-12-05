package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for check-in results on the database (repo root shared/core/vectors/
 * results.json), the one the Go core and the emulator check too. The Kotlin core ([Results],
 * on a real SQLite) is the reference. Calls the Kotlin API can't make (refused requests) are
 * the Go core's alone.
 */
class ResultsVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/results.json").readText())

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    @Test fun everyCallDoesWhatTheFileSays() {
        val cases = v.getJSONArray("cases").objects()
        assertTrue(cases.size >= 15)
        for (c in cases) {
            if (c.optString("error").isNotEmpty()) continue
            val about = c.getString("about")
            val db = GistDb(JdbcSql.open())
            load(db, c)
            val answer = runKotlin(db, c.getJSONObject("request"))
            assertTrue("$about: answer\n $answer\n file ${c.get("answer")}", JsonTrees.same(answer, c.get("answer"), c.toString()))
            val (slots, answers) = rows(db)
            val fileSlots = extrasParsed(c.getJSONArray("slotsAfter"))
            assertTrue("$about: slots after\n $slots\n file $fileSlots", JsonTrees.same(extrasParsed(slots), fileSlots, c.toString()))
            assertTrue("$about: answers after\n $answers\n file ${c.get("answersAfter")}",
                JsonTrees.same(answers, c.getJSONArray("answersAfter"), c.toString()))
        }
    }

    companion object {
        private val SLOT_COLS = listOf("profile" to "profile_id", "checkinId" to "checkin_id", "day" to "day", "time" to "time",
            "status" to "status", "early" to "early", "soft" to "soft", "rangAt" to "rang_at", "tookStart" to "took_start_s",
            "tookSteps" to "took_steps_s", "changedAt" to "changed_at", "extra" to "extra")
        private val ANSWER_COLS = listOf("profile" to "profile_id", "checkinId" to "checkin_id", "day" to "day", "time" to "time",
            "question" to "question_id", "yesNo" to "yes_no", "value" to "value")

        fun load(db: GistDb, c: JSONObject) {
            db.tx { w ->
                for ((key, table, cols) in listOf(Triple("slots", "slot_result", SLOT_COLS), Triple("answers", "answer", ANSWER_COLS))) {
                    val a = c.getJSONArray(key)
                    for (i in 0 until a.length()) {
                        val r = a.getJSONObject(i)
                        w.insert(table, cols.associate { (k, col) -> col to r.opt(k).takeIf { it != JSONObject.NULL }?.let { if (it is Int) it.toLong() else it } })
                    }
                }
            }
        }

        fun rows(db: GistDb): Pair<JSONArray, JSONArray> {
            fun read(sql: String, cols: List<Pair<String, String>>) = JSONArray().apply {
                db.sql.query(sql).forEach { r ->
                    put(JSONObject().apply {
                        cols.forEach { (k, col) ->
                            val v: Any? = when (col) {
                                "extra", "value" -> r.strOrNull(col)
                                "profile_id", "checkin_id", "day", "time", "status", "question_id" -> r.str(col)
                                else -> r.longOrNull(col)
                            }
                            put(k, v ?: JSONObject.NULL)
                        }
                    })
                }
            }
            return read("SELECT * FROM slot_result ORDER BY profile_id, checkin_id, day, time", SLOT_COLS) to
                read("SELECT * FROM answer ORDER BY profile_id, checkin_id, day, time, question_id", ANSWER_COLS)
        }

        /** [slots] with each extra (JSON text, written by either core) as an object, to compare as data. */
        fun extrasParsed(slots: JSONArray): JSONArray = JSONArray().apply {
            for (i in 0 until slots.length()) {
                val r = JSONObject(slots.getJSONObject(i).toString())
                (r.opt("extra") as? String)?.let { r.put("extra", JSONObject(it)) }
                put(r)
            }
        }

        private fun opt(a: JSONObject, k: String) = a.optString(k).takeIf { it.isNotEmpty() }

        /** Runs a request with the Kotlin core's [Results]; its answer as the Go core writes it. */
        fun runKotlin(db: GistDb, req: JSONObject): Any {
            val a = req.getJSONObject("args")
            val results = Results(db, a.getString("profile"))
            return when (req.getString("call")) {
                "results.query" -> {
                    val out = JSONObject()
                    results.query(opt(a, "checkinId"), opt(a, "day"), opt(a, "time")).forEach { (id, days) ->
                        out.put(id, JSONObject().apply {
                            days.forEach { (day, times) -> put(day, JSONObject().apply { times.forEach { (t, s) -> put(t, ResultRows.toJson(s)) } }) }
                        })
                    }
                    out
                }
                "results.put" -> {
                    val slots = a.getJSONArray("slots").let { s ->
                        (0 until s.length()).map { i ->
                            s.getJSONObject(i).let { Results.At(it.getString("checkinId"), it.getString("day"), it.getString("time")) to it.getJSONObject("slot") }
                        }
                    }
                    results.put(slots, opt(a, "replace"))
                    JSONObject.NULL
                }
                "results.delete" -> {
                    results.delete(a.getString("checkinId"), opt(a, "day"), opt(a, "time"))
                    JSONObject.NULL
                }
                else -> error("unknown call")
            }
        }
    }
}

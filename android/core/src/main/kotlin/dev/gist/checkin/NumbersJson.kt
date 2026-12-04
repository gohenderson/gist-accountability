package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * The Go core's JSON for stats and grouping (shared/core stats, grouping): questions, a day's
 * results, results by day, and check-ins as grouping sees them. Used by the app's Go adapter
 * and by tests.
 */
object NumbersJson {
    fun question(q: Question): JSONObject = JSONObject().put("id", q.id).put("yesIsGood", q.yesIsGood).put("type", q.type)

    fun questions(qs: List<Question>): String = JSONArray(qs.map { question(it) }).toString()

    fun slot(r: SlotResult): JSONObject = JSONObject().put("status", r.status)
        .put("answers", JSONObject(r.answers as Map<*, *>)).put("values", JSONObject(r.values as Map<*, *>))
        .put("took", r.took?.let { JSONObject().put("start", it.start ?: JSONObject.NULL).put("steps", it.steps) } ?: JSONObject.NULL)

    fun day(day: Map<String, SlotResult>): JSONObject = JSONObject().apply { day.forEach { (t, r) -> put(t, slot(r)) } }

    fun results(results: Map<String, Map<String, SlotResult>>): String =
        JSONObject().apply { results.forEach { (d, day) -> put(d, day(day)) } }.toString()

    fun strings(list: Collection<String>): String = JSONArray(list).toString()

    /** Check-ins for grouping, each by its position in [checkins] (so a repeated id can't confuse them). */
    fun items(checkins: List<Checkin>, next: Map<Int, Long?> = emptyMap(), score: Map<Int, Double?> = emptyMap()): String =
        JSONArray(checkins.mapIndexed { i, c ->
            JSONObject().put("id", "$i").put("name", c.name).put("category", c.category)
                .put("next", next[i] ?: JSONObject.NULL).put("score", score[i] ?: JSONObject.NULL)
        }).toString()

    fun stringList(json: String): List<String> = JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } }
}

package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Check-in results on the database (tables slot_result and answer, [ResultRows]) through the
 * Kotlin core, the Go core or both (GoCore piece RESULTS; shared/core package results, calls
 * "results.query", "results.put", "results.delete"). [Store] decides what to write (soft,
 * merged answers, when it changed); this reads and writes it.
 */
class Results(private val db: GistDb, private val profile: String) {
    /** Where a slot is. */
    data class At(val checkinId: String, val day: String, val time: String)

    private fun usesGo() = GoCore.go != null && GoCore.useFor(GoCore.RESULTS) != GoCore.Use.KOTLIN

    private fun request(call: String, args: JSONObject): String =
        JSONObject().put("call", "results.$call").put("args", args.put("profile", profile)).toString()

    /** The slots for a check-in, day and time, each optional: check-in → day → time → slot. */
    fun query(checkinId: String? = null, day: String? = null, time: String? = null): Map<String, Map<String, Map<String, ResultRows.Slot>>> {
        val kotlin = {
            val where = StringBuilder("profile_id = ?")
            val args = mutableListOf(profile)
            listOf("checkin_id" to checkinId, "day" to day, "time" to time).forEach { (col, v) ->
                if (v != null) { where.append(" AND $col = ?"); args += v }
            }
            ResultRows.query(db.sql, where.toString(), *args.toTypedArray())
        }
        if (!usesGo()) return kotlin()
        return db.tx { w ->
            val req = request("query", JSONObject().put("checkinId", checkinId ?: "").put("day", day ?: "").put("time", time ?: ""))
            GoCore.pick(GoCore.RESULTS, { req }, kotlin) { g -> decode(g.run(w, req)) }
        }
    }

    /** Writes [slots] (as JSON: [ResultRows.toJson]'s form), each replacing what was there; [replace]: forget that check-in's other results first. */
    fun put(slots: List<Pair<At, JSONObject>>, replace: String? = null) = write("put", {
        JSONObject().put("replace", replace ?: "").put("slots", JSONArray().apply {
            slots.forEach { (at, s) -> put(JSONObject().put("checkinId", at.checkinId).put("day", at.day).put("time", at.time).put("slot", s)) }
        })
    }) { w ->
        if (replace != null) ResultRows.delete(w, profile, replace)
        slots.forEach { (at, s) -> ResultRows.put(w, profile, at.checkinId, at.day, at.time, ResultRows.fromJson(s)) }
    }

    /** Forgets [checkinId]'s results (on [day], at [time]). */
    fun delete(checkinId: String, day: String? = null, time: String? = null) = write("delete", {
        JSONObject().put("checkinId", checkinId).put("day", day ?: "").put("time", time ?: "")
    }) { w -> ResultRows.delete(w, profile, checkinId, day, time) }

    private fun write(call: String, args: () -> JSONObject, kotlin: (SqlTx) -> Unit) = db.tx { w ->
        if (!usesGo()) return@tx kotlin(w)
        val req = request(call, args())
        GoCore.pickWrite(GoCore.RESULTS, w, { req }, { snapshot(it) }, { kotlin(w) }) { g -> g.run(w, req); Unit }
    }

    /** This profile's slot_result and answer rows, for comparing the two cores' writes. */
    private fun snapshot(w: SqlTx): String {
        val slots = w.queryTyped("SELECT * FROM slot_result WHERE profile_id = ? ORDER BY checkin_id, day, time", profile).map { r ->
            r.entries().mapValues { (k, v) -> if (k == "extra" && v is String) runCatching { JSONObject(v).toString() }.getOrDefault(v) else v }
        }
        val answers = w.queryTyped("SELECT * FROM answer WHERE profile_id = ? ORDER BY checkin_id, day, time, question_id", profile).map { it.entries() }
        return (slots + answers).joinToString("\n")
    }

    companion object {
        /** The Go core's answer to "results.query". */
        fun decode(answer: String): Map<String, Map<String, Map<String, ResultRows.Slot>>> {
            val o = JSONObject(answer)
            val out = sortedMapOf<String, Map<String, Map<String, ResultRows.Slot>>>()
            o.keys().forEach { id ->
                val days = o.getJSONObject(id)
                val d = sortedMapOf<String, Map<String, ResultRows.Slot>>()
                days.keys().forEach { day ->
                    val times = days.getJSONObject(day)
                    d[day] = sortedMapOf<String, ResultRows.Slot>().apply { times.keys().forEach { t -> put(t, ResultRows.fromJson(times.getJSONObject(t))) } }
                }
                out[id] = d
            }
            return out
        }
    }
}

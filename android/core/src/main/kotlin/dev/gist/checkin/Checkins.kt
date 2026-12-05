package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * A profile's check-ins, waiting list and deletions on the database ([CheckinRows],
 * [PendingRows], [DeletedRows]) through the Kotlin core, the Go core or both (GoCore piece
 * CHECKINS; shared/core package checkins: "checkins.read", "checkins.write", "pending.read",
 * "pending.write", "deleted.read", "deleted.write"). Check-ins cross in their canonical stored
 * form ([Store.checkinJson]), with backlogAt kept for one that isn't a task. [Store] decides
 * what to write (stamps, deletions, order); this reads and writes it.
 */
class Checkins(private val db: GistDb, private val profile: String) {
    private fun usesGo() = GoCore.go != null && GoCore.useFor(GoCore.CHECKINS) != GoCore.Use.KOTLIN

    private fun request(call: String, args: JSONObject): String =
        JSONObject().put("call", call).put("args", args.put("profile", profile)).toString()

    private fun <T> read(call: String, kotlin: () -> T, decode: (String) -> T): T {
        if (!usesGo()) return kotlin()
        return db.tx { w ->
            val req = request(call, JSONObject())
            GoCore.pick(GoCore.CHECKINS, { req }, kotlin) { g -> decode(g.run(w, req)) }
        }
    }

    private fun write(call: String, args: () -> JSONObject, kotlin: (SqlTx) -> Unit) = db.tx { w ->
        if (!usesGo()) return@tx kotlin(w)
        val req = request(call, args())
        GoCore.pickWrite(GoCore.CHECKINS, w, { call }, { snapshot(it) }, { kotlin(w) }) { g -> g.run(w, req); Unit }
    }

    fun read(): List<Checkin> = read("checkins.read", { CheckinRows.read(db.sql, profile) }) { answer ->
        JSONArray(answer).let { a -> (0 until a.length()).map { Store.parseCheckinKotlin(a.getJSONObject(it)) } }
    }

    /** Replaces the check-ins with [list], in its order; [gone]: deleted ones, whose comments go too. */
    fun write(list: List<Checkin>, gone: Collection<String>) = write("checkins.write", {
        JSONObject().put("checkins", JSONArray(list.map { toJson(it) })).put("gone", JSONArray(gone.toList()))
    }) { w ->
        CheckinRows.write(w, profile, list)
        gone.forEach { w.delete("comment", "profile_id = ? AND thread = ?", profile, it) }
    }

    /**
     * Saves [list] as the check-ins with Store's stamps (the Go core's checkins.save does them
     * itself; [kotlin] is Store's own version) and returns them as saved.
     */
    fun save(list: List<Checkin>, now: Long, kotlin: (SqlTx) -> List<Checkin>): List<Checkin> = db.tx { w ->
        if (!usesGo()) return@tx kotlin(w)
        val req = request("checkins.save", JSONObject().put("checkins", JSONArray(list.map { toJson(it) })).put("now", now))
        GoCore.pickWrite(GoCore.CHECKINS, w, { "checkins.save" }, { snapshot(it) }, { kotlin(w) }) { g ->
            JSONArray(g.run(w, req)).let { a -> (0 until a.length()).map { Store.parseCheckinKotlin(a.getJSONObject(it)) } }
        }
    }

    fun pending(): List<Pending> = read("pending.read", { PendingRows.read(db.sql, profile) }) { answer ->
        JSONArray(answer).let { a ->
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Pending(o.getString("checkinId"), o.getString("day"), o.getString("time"), o.getBoolean("practice")) } }
        }
    }

    fun writePending(list: List<Pending>) = write("pending.write", {
        JSONObject().put("pending", JSONArray(list.map {
            JSONObject().put("checkinId", it.checkinId).put("day", it.day).put("time", it.time).put("practice", it.practice)
        }))
    }) { w -> PendingRows.write(w, profile, list) }

    fun deleted(): Map<String, Long> = read("deleted.read", { DeletedRows.read(db.sql, profile) }) { answer ->
        JSONObject(answer).let { o -> o.keys().asSequence().associateWith { o.getLong(it) } }
    }

    fun writeDeleted(map: Map<String, Long>) = write("deleted.write", {
        JSONObject().put("deleted", JSONArray(map.map { (id, at) -> JSONArray().put(id).put(at) }))
    }) { w -> DeletedRows.write(w, profile, map) }

    /** This profile's rows in every table these calls write, for comparing the two cores' writes. */
    private fun snapshot(w: SqlTx): String = TABLES.joinToString("\n") { (table, order) ->
        w.queryTyped("SELECT * FROM $table WHERE profile_id = ? ORDER BY $order", profile).joinToString("\n") { "$table ${it.entries()}" }
    } + "\n" + w.queryTyped("SELECT id, thread FROM comment WHERE profile_id = ? ORDER BY id", profile).joinToString("\n") { "comment ${it.entries()}" } +
        "\n" + Settings.snapshot(w, profile, Store.PREFS)

    companion object {
        private val TABLES = listOf(
            "checkin" to "id", "checkin_trigger" to "checkin_id, position", "step" to "checkin_id, position",
            "question" to "checkin_id, step_position, position", "checkin_share" to "checkin_id, connection_id",
            "pending" to "seq", "deleted_item" to "item_id",
        )

        /** [c] as it crosses: the canonical stored form, with backlogAt for one that isn't a task too. */
        fun toJson(c: Checkin): JSONObject = Store.checkinJsonKotlin(c).also { o ->
            if (!c.task) c.backlogAt?.let { o.put("backlogAt", it) }
        }
    }
}

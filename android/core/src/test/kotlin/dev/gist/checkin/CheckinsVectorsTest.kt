package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for check-ins, the waiting list and deletions on the database (repo root
 * shared/core/vectors/checkins.json), the one the Go core and the emulator check too. The
 * Kotlin core ([Checkins], on a real SQLite) is the reference: each case's check-ins are written
 * by it, the request is run, and every table must match the file.
 */
class CheckinsVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/checkins.json").readText())

    @Test fun everyCallDoesWhatTheFileSays() {
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 10)
        for (c in cases) {
            if (c.optString("error").isNotEmpty()) continue
            val about = c.getString("about")
            val db = GistDb(JdbcSql.open())
            load(db, c)
            val answer = runKotlin(db, c.getJSONObject("request"))
            assertTrue("$about: answer\n $answer\n file ${c.get("answer")}", JsonTrees.same(answer, c.get("answer"), c.toString()))
            val tables = tables(db)
            val file = c.getJSONObject("tablesAfter")
            file.keys().forEach { t ->
                assertTrue("$about: $t after\n ${tables.get(t)}\n file ${file.get(t)}", JsonTrees.same(tables.get(t), file.get(t), c.toString()))
            }
        }
    }

    companion object {
        val ORDER = mapOf(
            "checkin" to "profile_id, id", "checkin_trigger" to "profile_id, checkin_id, position", "step" to "profile_id, checkin_id, position",
            "question" to "profile_id, checkin_id, step_position, position", "checkin_share" to "profile_id, checkin_id, connection_id",
            "pending" to "profile_id, seq", "deleted_item" to "profile_id, item_id", "setting" to "profile_id, ns, key",
        )

        fun load(db: GistDb, c: JSONObject) {
            val byProfile = c.getJSONObject("checkins")
            byProfile.keys().asSequence().sorted().forEach { p ->
                val a = byProfile.getJSONArray(p)
                Checkins(db, p).write((0 until a.length()).map { Store.parseCheckin(a.getJSONObject(it)) }, emptyList())
            }
            val pending = c.getJSONArray("pending")
            (0 until pending.length()).map { pending.getJSONObject(it) }.groupBy { it.getString("profile") }.forEach { (p, l) ->
                Checkins(db, p).writePending(l.map { Pending(it.getString("checkinId"), it.getString("day"), it.getString("time"), it.getBoolean("practice")) })
            }
            db.tx { w ->
                c.getJSONArray("deleted").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        w.insert("deleted_item", mapOf("profile_id" to it.getString("profile"), "item_id" to it.getString("id"), "deleted_at" to it.getLong("at")))
                    }
                }
                c.getJSONArray("settings").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        w.insert("setting", mapOf("profile_id" to it.getString("profile"), "ns" to it.getString("ns"), "key" to it.getString("key"),
                            "type" to it.getString("type"), "value" to (if (it.isNull("value")) null else it.getString("value"))))
                    }
                }
                c.getJSONArray("comments").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        w.insert("comment", mapOf("profile_id" to it.getString("profile"), "id" to it.getString("id"), "thread" to it.getString("thread"),
                            "text" to "", "author_name" to "", "mine" to 0, "via" to "", "created_at" to 0L, "updated_at" to 0L, "deleted" to 0, "got_at" to 0L))
                    }
                }
            }
        }

        fun tables(db: GistDb): JSONObject {
            val out = JSONObject()
            ORDER.forEach { (t, order) ->
                out.put(t, JSONArray().apply {
                    db.sql.query("SELECT * FROM $t ORDER BY $order").forEach { r ->
                        put(JSONObject().apply { r.entries().forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } })
                    }
                })
            }
            out.put("comment", JSONArray().apply {
                db.sql.query("SELECT profile_id, id, thread FROM comment ORDER BY profile_id, id").forEach { r ->
                    put(JSONObject().put("profile_id", r.str("profile_id")).put("id", r.str("id")).put("thread", r.str("thread")))
                }
            })
            return out
        }

        fun runKotlin(db: GistDb, req: JSONObject): Any {
            val a = req.getJSONObject("args")
            val rows = Checkins(db, a.getString("profile"))
            fun strings(k: String) = a.optJSONArray(k)?.let { x -> (0 until x.length()).map { x.getString(it) } } ?: emptyList()
            return when (req.getString("call")) {
                "checkins.read" -> JSONArray(rows.read().map { Checkins.toJson(it) })
                "checkins.write" -> {
                    val list = a.getJSONArray("checkins").let { x -> (0 until x.length()).map { Store.parseCheckin(x.getJSONObject(it)) } }
                    rows.write(list, strings("gone"))
                    JSONObject.NULL
                }
                "pending.read" -> JSONArray(rows.pending().map {
                    JSONObject().put("checkinId", it.checkinId).put("day", it.day).put("time", it.time).put("practice", it.practice)
                })
                "pending.write" -> {
                    val l = a.getJSONArray("pending").let { x -> (0 until x.length()).map { x.getJSONObject(it) } }
                    rows.writePending(l.map { Pending(it.getString("checkinId"), it.getString("day"), it.getString("time"), it.getBoolean("practice")) })
                    JSONObject.NULL
                }
                "deleted.read" -> JSONObject(rows.deleted() as Map<*, *>)
                "deleted.write" -> {
                    val l = a.getJSONArray("deleted")
                    rows.writeDeleted((0 until l.length()).associate { l.getJSONArray(it).let { p -> p.getString(0) to p.getLong(1) } })
                    JSONObject.NULL
                }
                "checkins.save" -> {
                    val list = a.getJSONArray("checkins").let { x -> (0 until x.length()).map { Store.parseCheckin(x.getJSONObject(it)) } }
                    val now = a.getLong("now")
                    val store = Store(db, a.getString("profile"), Clock { now })
                    store.checkins = list
                    JSONArray(store.checkins.map { Checkins.toJson(it) })
                }
                "settings.load" -> {
                    val out = JSONObject()
                    db.prefs(a.getString("profile"), a.getString("ns")).getAll().forEach { (k, v) ->
                        val e = Settings.put(k, v)
                        out.put(k, JSONObject().put("type", e.getString("type")).put("value", e.get("value")))
                    }
                    out
                }
                "settings.commit" -> {
                    val e = db.prefs(a.getString("profile"), a.getString("ns")).edit()
                    if (a.getBoolean("clear")) e.clear()
                    a.getJSONArray("puts").let { x ->
                        for (i in 0 until x.length()) x.getJSONObject(i).let { p ->
                            val k = p.getString("key")
                            when (p.optString("type")) {
                                "" -> e.remove(k)
                                "i" -> e.putInt(k, p.getInt("value"))
                                "l" -> e.putLong(k, p.getLong("value"))
                                "b" -> e.putBoolean(k, p.getBoolean("value"))
                                "f" -> e.putFloat(k, p.getString("value").toFloat())
                                "s" -> e.putString(k, p.getString("value"))
                                "set" -> e.putStringSet(k, p.getJSONArray("value").let { s -> (0 until s.length()).map { s.getString(it) }.toSet() })
                            }
                        }
                    }
                    e.commit()
                    JSONObject.NULL
                }
                else -> error("unknown call")
            }
        }
    }
}

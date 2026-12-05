package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for profiles and device-wide values (repo root shared/core/vectors/
 * profiles.json), the one the Go core and the emulator check too. The Kotlin core
 * ([ProfileList], [GistDb.state], [GistDb.deleteProfile], on a real SQLite) is the reference.
 */
class ProfilesVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/profiles.json").readText())

    @Test fun everyCallDoesWhatTheFileSays() {
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 15)
        for (c in cases) {
            if (c.optString("error").isNotEmpty()) continue
            val about = c.getString("about")
            val sql = JdbcSql.open(create = false)
            sql.tx { w -> GistDb.SCHEMA.forEach { w.exec(it) } }
            val db = GistDb(sql)
            load(db, c.getJSONObject("tables"))
            val answer = runKotlin(db, c.getJSONObject("request"))
            assertTrue("$about: answer\n $answer\n file ${c.get("answer")}", JsonTrees.same(answer, c.get("answer"), c.toString()))
            val after = after(db)
            for (k in listOf("profileAfter", "appStateAfter", "countsAfter")) {
                assertTrue("$about: $k\n ${after.get(k)}\n file ${c.get(k)}", JsonTrees.same(after.get(k), c.get(k), c.toString()))
            }
        }
    }

    companion object {
        fun load(db: GistDb, tables: JSONObject) {
            db.tx { w ->
                // Parents first, for the foreign keys.
                (listOf("profile", "app_state", "checkin", "step", "slot_result") + tables.keys().asSequence().sorted()).distinct().forEach { t ->
                    val rows = tables.optJSONArray(t) ?: return@forEach
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        w.insert(t, r.keys().asSequence().associateWith { k -> r.get(k).let { x -> if (x is Int) x.toLong() else x } })
                    }
                }
            }
        }

        fun after(db: GistDb): JSONObject {
            fun rows(sql: String) = JSONArray().apply {
                db.sql.query(sql).forEach { r -> put(JSONObject().apply { r.entries().forEach { (k, x) -> put(k, x ?: JSONObject.NULL) } }) }
            }
            val counts = JSONObject()
            (GistDb.PROFILE_TABLES + GistDb.CHILD_TABLES).forEach { t ->
                counts.put(t, JSONObject().apply {
                    db.sql.query("SELECT profile_id, COUNT(*) AS n FROM $t GROUP BY profile_id").forEach { put(it.str("profile_id"), it.long("n")) }
                })
            }
            return JSONObject().put("profileAfter", rows("SELECT * FROM profile ORDER BY rowid"))
                .put("appStateAfter", rows("SELECT * FROM app_state ORDER BY key")).put("countsAfter", counts)
        }

        fun runKotlin(db: GistDb, req: JSONObject): Any {
            val a = req.getJSONObject("args")
            val id = a.optString("profileId")
            return when (req.getString("call")) {
                "profiles.all" -> JSONArray(ProfileList.all(db).map { JSONObject().put("id", it.id).put("name", it.name) })
                "profiles.add" -> ProfileList.insert(db, id, a.getString("name")).let { JSONObject().put("id", it.id).put("name", it.name) }
                "profiles.rename" -> { ProfileList.rename(db, id, a.getString("name")); JSONObject.NULL }
                "profiles.delete" -> { db.deleteProfile(id); JSONObject.NULL }
                "profiles.current" -> ProfileList.current(db)
                "profiles.setCurrent" -> { ProfileList.setCurrent(db, id); JSONObject.NULL }
                "state.get" -> db.state(a.getString("key")) ?: JSONObject.NULL
                "state.set" -> { db.setState(a.getString("key"), if (a.isNull("value")) null else a.getString("value")); JSONObject.NULL }
                else -> error("unknown call")
            }
        }
    }
}

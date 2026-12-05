package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for backups as data (repo root shared/core/vectors/backup.json): export,
 * parse and plan, the one the Go core and the emulator check too. The Kotlin core ([Backup]) is
 * the reference. A file that can't be imported is compared by its problem (the details are
 * each core's own words).
 */
class BackupVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/backup.json").readText())

    @Test fun everyCallDoesWhatTheFileSays() {
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val about = c.getString("about")
            val db = GistDb(JdbcSql.open())
            val backup = load(db, c)
            val answer = runKotlin(backup, c.getJSONObject("request"))
            val want = c.get("answer")
            if (want is JSONObject && want.has("problem")) {
                assertEquals(about, want.getString("problem"), (answer as JSONObject).optString("problem"))
            } else {
                assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(answer, want, c.toString()))
            }
        }
    }

    companion object {
        fun load(db: GistDb, c: JSONObject): Backup {
            val store = Store(db, "p")
            store.checkins = c.getJSONArray("checkins").let { a -> (0 until a.length()).map { Store.parseCheckin(a.getJSONObject(it)) } }
            val slots = c.getJSONArray("slots")
            Results(db, "p").put((0 until slots.length()).map { i ->
                slots.getJSONObject(i).let { Results.At(it.getString("checkinId"), it.getString("day"), it.getString("time")) to it.getJSONObject("slot") }
            })
            db.tx { w ->
                val cm = c.getJSONArray("comments")
                for (i in 0 until cm.length()) cm.getJSONObject(i).let { r ->
                    w.insert("comment", mapOf("profile_id" to "p", "id" to r.getString("id"), "thread" to r.getString("thread"),
                        "text" to r.getString("text"), "author_name" to r.getString("name"), "mine" to bit(r.getBoolean("mine")),
                        "via" to r.getString("via"), "created_at" to r.getLong("at"), "updated_at" to r.getLong("updatedAt"),
                        "deleted" to bit(r.getBoolean("deleted")), "got_at" to r.getLong("gotAt")))
                }
            }
            return Backup(store, Comments(db, "p", { "Gary" }), BackupTest.FakeMedia(), BackupTest.FakeAlarms())
        }

        private fun checkins(a: JSONArray) = (0 until a.length()).map { Store.parseCheckin(a.getJSONObject(it)) }

        fun runKotlin(backup: Backup, req: JSONObject): Any {
            val a = req.getJSONObject("args")
            return when (req.getString("call")) {
                "backup.export" -> {
                    val ch = a.getJSONArray("choices")
                    backup.exportTree((0 until ch.length()).map { ch.getJSONObject(it).let { o -> Backup.ExportChoice(o.getString("checkinId"), o.getBoolean("withHistory")) } },
                        a.getString("exportedAt"))
                }
                "backup.parse" -> {
                    val p = backup.parseTree(a.opt("root"))
                    if (p.problem != null) JSONObject().put("problem", p.problem)
                    else JSONObject().put("checkins", JSONArray(p.checkins.map { Store.checkinJson(it) })).put("entries", p.entries)
                        .put("comments", JSONObject().apply { p.comments.forEach { (k, l) -> put(k, l) } })
                }
                "backup.plan" -> {
                    val im = a.getJSONArray("imports")
                    val choices = (0 until im.length()).map {
                        im.getJSONObject(it).let { o -> Backup.ImportChoice(o.getString("checkinId"), Backup.Mode.valueOf(o.getString("mode").uppercase()), o.getBoolean("withHistory")) }
                    }
                    val ids = a.getJSONArray("newIds").let { x -> (0 until x.length()).map { x.getString(it) } }
                    JSONArray(Backup.planKotlin(checkins(a.getJSONArray("local")), checkins(a.getJSONArray("file")), choices, ids).map {
                        JSONObject().put("fileId", it.fileId).put("mode", it.mode.name.lowercase()).put("id", it.id).put("name", it.name)
                    })
                }
                else -> error("unknown call")
            }
        }
    }
}

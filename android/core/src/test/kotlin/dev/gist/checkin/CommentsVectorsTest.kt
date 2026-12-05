package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for comments on the database (repo root shared/core/vectors/comments.json),
 * the one the Go core checks too (and the emulator, through the Go core on Android's SQLite).
 * The Kotlin core is the reference: each request, run by [Comments] on a real SQLite with the
 * case's rows, must give the file's answer and leave the file's rows.
 */
class CommentsVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/comments.json").readText())

    private fun cases(): List<JSONObject> = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun everyCallDoesWhatTheFileSays() {
        val all = cases()
        assertTrue(all.size >= 20)
        for (c in all) {
            val about = c.getString("about")
            val db = GistDb(JdbcSql.open())
            load(db, c)
            val answer = runKotlin(db, c.getJSONObject("request"))
            assertTrue("$about: answer\n $answer\n file ${c.get("answer")}", JsonTrees.same(answer, c.get("answer"), c.toString()))
            val (comments, effects) = rows(db)
            assertTrue("$about: comments after\n $comments\n file ${c.get("commentsAfter")}",
                JsonTrees.same(comments, c.getJSONArray("commentsAfter"), c.toString()))
            assertEquals("$about: effects after", c.getJSONArray("effectsAfter").length(), effects.length())
            for (i in 0 until effects.length()) {
                val mine = effects.getJSONObject(i)
                val file = c.getJSONArray("effectsAfter").getJSONObject(i)
                val payloads = JsonTrees.same(JSONObject(mine.remove("payload") as String), JSONObject(file.remove("payload") as String))
                assertTrue("$about: effect $i\n $mine\n file $file", payloads && JsonTrees.same(mine, file))
            }
        }
    }

    companion object {
        /** Puts a case's comment and pending_effect rows into [db]. */
        fun load(db: GistDb, c: JSONObject) {
            db.tx { w ->
                c.getJSONArray("comments").forEachObject { r ->
                    w.insert("comment", mapOf("profile_id" to r.getString("profile"), "id" to r.getString("id"), "thread" to r.getString("thread"),
                        "text" to r.getString("text"), "author_name" to r.getString("name"), "mine" to bit(r.getBoolean("mine")),
                        "via" to r.getString("via"), "created_at" to r.getLong("at"), "updated_at" to r.getLong("updatedAt"),
                        "deleted" to bit(r.getBoolean("deleted")), "got_at" to r.getLong("gotAt")))
                }
                c.getJSONArray("effects").forEachObject { e ->
                    w.insert("pending_effect", mapOf("profile_id" to e.getString("profile"), "kind" to e.getString("kind"), "key" to e.getString("key"),
                        "seq" to e.getLong("seq"), "payload" to e.getString("payload"), "created_at" to e.getLong("createdAt"),
                        "failures" to e.getLong("failures")))
                }
            }
        }

        /** The comment and pending_effect rows, in the file's order. */
        fun rows(db: GistDb): Pair<JSONArray, JSONArray> {
            val comments = JSONArray()
            db.sql.query("SELECT * FROM comment ORDER BY profile_id, id").forEach { r ->
                comments.put(JSONObject().put("profile", r.str("profile_id")).put("id", r.str("id")).put("thread", r.str("thread"))
                    .put("text", r.str("text")).put("name", r.str("author_name")).put("mine", r.bool("mine")).put("via", r.str("via"))
                    .put("at", r.long("created_at")).put("updatedAt", r.long("updated_at")).put("deleted", r.bool("deleted"))
                    .put("gotAt", r.long("got_at")))
            }
            val effects = JSONArray()
            db.sql.query("SELECT * FROM pending_effect ORDER BY profile_id, kind, key").forEach { r ->
                effects.put(JSONObject().put("profile", r.str("profile_id")).put("kind", r.str("kind")).put("key", r.str("key"))
                    .put("seq", r.long("seq")).put("payload", r.str("payload")).put("createdAt", r.long("created_at"))
                    .put("failures", r.long("failures")))
            }
            return comments to effects
        }

        private fun JSONArray.forEachObject(f: (JSONObject) -> Unit) { for (i in 0 until length()) f(getJSONObject(i)) }

        private fun strings(a: JSONArray?): List<String> = a?.let { (0 until it.length()).map { i -> it.getString(i) } } ?: emptyList()

        /** Runs a request with the Kotlin core's [Comments] and writes its answer as the Go core does. */
        fun runKotlin(db: GistDb, req: JSONObject): Any {
            val a = req.getJSONObject("args")
            val ids = ArrayDeque(if (a.has("id")) listOf(a.getString("id")) else strings(a.optJSONArray("newIds")))
            val comments = Comments(db, a.getString("profile"), { a.optString("name") }, Clock { 0 }, newId = { ids.removeFirstOrNull() ?: "?" })
            val now = a.optLong("now")
            fun record(c: Comment?): Any = c?.let { Comments.recordJson(it) } ?: JSONObject.NULL
            fun list(l: List<Comment>) = JSONArray(l.map { Comments.recordJson(it) })
            fun items(): Map<String, String> = LinkedHashMap<String, String>().apply {
                a.getJSONArray("items").let { arr -> for (i in 0 until arr.length()) arr.getJSONArray(i).let { put(it.getString(0), it.getString(1)) } }
            }
            fun taken(news: List<Comment>?) = JSONObject().put("news", list(news.orEmpty())).put("changed", news != null)
            val linkId = a.optString("linkId")
            val mine = strings(a.optJSONArray("shared")).map { Checkin(it, it, sharedWith = setOf(linkId)) }
            return when (req.getString("call")) {
                "comments.all" -> list(comments.all())
                "comments.on" -> list(comments.on(a.getString("thread")))
                "comments.get" -> record(comments.get(a.getString("id")))
                "comments.add" -> record(comments.add(a.getString("thread"), a.getString("text"), now))
                "comments.edit" -> comments.edit(a.getString("id"), a.getString("text"), now)
                "comments.delete" -> comments.delete(a.getString("id"), now)
                "comments.restore" -> comments.restore(a.getString("thread"), a.getJSONArray("list"), a.getBoolean("keepIds"), now)
                "comments.takeDeviceItems" -> {
                    Store(db, a.getString("profile")).deleted = strings(a.optJSONArray("gone")).associateWith { 1L }
                    taken(comments.takeDeviceItems(items(), now))
                }
                "comments.linkItems" -> {
                    val out = JSONArray()
                    Comments(db, a.getString("profile"), { a.getString("myName") }).linkItems(linkId, mine)
                        .forEach { (k, item) -> out.put(JSONObject().put("key", k).put("item", JSONObject(item))) }
                    out
                }
                "comments.takeLinkItems" -> taken(comments.takeLinkItems(linkId, items(), mine, now))
                else -> error("unknown call")
            }
        }
    }
}

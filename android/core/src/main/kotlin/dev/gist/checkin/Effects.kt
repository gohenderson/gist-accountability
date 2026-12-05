package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Effects a command asked for that haven't been carried out yet: table pending_effect
 * (shared/core CONTRACT.md, "Effects"). A command writes them in its own transaction; [run]
 * carries them out after the command, at start and on resume, and deletes each one it did
 * (only up to the seq it did, so a newer write of the same effect isn't lost). Every effect is
 * "bring this thing up to date", so doing one twice is harmless.
 *
 * Kinds so far: [NOTIFICATION] for new comments (key "comments:<thread>", payload {"v":1,
 * "thread", "ids"}).
 */
object Effects {
    const val NOTIFICATION = "notification"

    data class Effect(val profile: String, val kind: String, val key: String, val seq: Long, val payload: String,
                      val createdAt: Long, val failures: Int)

    /** Writes effect ([kind], [key]): replaces its payload and raises its seq if it's there (SQLite 3.22 has no upsert). */
    fun put(w: SqlTx, profile: String, kind: String, key: String, payload: String, now: Long) {
        w.exec("UPDATE pending_effect SET seq = seq + 1, payload = ? WHERE profile_id = ? AND kind = ? AND key = ?", payload, profile, kind, key)
        w.exec("INSERT OR IGNORE INTO pending_effect (profile_id, kind, key, seq, payload, created_at) VALUES (?, ?, ?, 1, ?, ?)",
            profile, kind, key, payload, now)
    }

    fun commentsKey(thread: String) = "comments:$thread"

    /** Asks for a notification of new comments [ids] on [thread], adding them to any still waiting. */
    fun notifyComments(w: SqlTx, profile: String, thread: String, ids: List<String>, now: Long) {
        val key = commentsKey(thread)
        val cur = w.query("SELECT payload FROM pending_effect WHERE profile_id = ? AND kind = ? AND key = ?", profile, NOTIFICATION, key)
            .firstOrNull()?.str("payload")
        val all = LinkedHashSet<String>()
        if (cur != null) {
            val old = runCatching { JSONObject(cur) }.getOrNull()?.optJSONArray("ids")
            if (old != null) for (i in 0 until old.length()) old.optString(i, "").takeIf { it.isNotEmpty() }?.let { all += it }
        }
        all += ids
        put(w, profile, NOTIFICATION, key, JSONObject().put("v", 1).put("thread", thread).put("ids", JSONArray(all.toList())).toString(), now)
    }

    /** The effects waiting in [profile], oldest first. */
    fun pending(db: GistDb, profile: String): List<Effect> =
        db.sql.query("SELECT * FROM pending_effect WHERE profile_id = ? ORDER BY created_at, kind, key", profile).map { read(it) }

    /** Every profile's effects (for Diagnostics). */
    fun all(db: GistDb): List<Effect> = db.sql.query("SELECT * FROM pending_effect ORDER BY profile_id, created_at").map { read(it) }

    private fun read(r: Row) = Effect(r.str("profile_id"), r.str("kind"), r.str("key"), r.long("seq"), r.str("payload"),
        r.long("created_at"), r.int("failures"))

    /** [e] is done: deleted, unless it was written again since. */
    fun done(db: GistDb, e: Effect) {
        db.tx { w -> w.delete("pending_effect", "profile_id = ? AND kind = ? AND key = ? AND seq <= ?", e.profile, e.kind, e.key, e.seq) }
    }

    /** [e] failed: it stays, with one more failure. */
    fun failed(db: GistDb, e: Effect) {
        db.tx { w ->
            w.exec("UPDATE pending_effect SET failures = failures + 1 WHERE profile_id = ? AND kind = ? AND key = ?", e.profile, e.kind, e.key)
        }
    }

    /**
     * Carries out [profile]'s effects with [host], deleting each one done; one that fails (or
     * that this version doesn't know) stays, with its failures counted. How many it did.
     */
    fun run(db: GistDb, profile: String, host: Host): Int {
        var n = 0
        for (e in pending(db, profile)) {
            val ok = try {
                carry(db, e, host)
            } catch (ex: Exception) {
                false
            }
            if (ok) {
                done(db, e)
                n++
            } else {
                failed(db, e)
            }
        }
        return n
    }

    private fun carry(db: GistDb, e: Effect, host: Host): Boolean {
        if (e.kind == NOTIFICATION && e.key.startsWith("comments:")) {
            val o = JSONObject(e.payload)
            val ids = o.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } }
            val comments = Comments(db, e.profile, myName = { "" })
            val news = ids.mapNotNull { comments.get(it) }.filter { !it.deleted && !it.mine }
            if (news.isNotEmpty()) host.showComments(news)
            return true
        }
        return false
    }
}

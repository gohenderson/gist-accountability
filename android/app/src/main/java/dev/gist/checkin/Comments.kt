package dev.gist.checkin

import android.content.ContentValues
import android.content.Context
import android.view.View
import org.json.JSONObject

/**
 * A comment on a check-in, task or note. [thread] says what it's on: one of yours (its id), or
 * something a connection shares ("<connection id>/<their id>", the same for the shared card and
 * the copy you added, see [Checkin.linkedFrom]).
 *
 * [mine]: you wrote it (on any of your devices); only yours can be edited or deleted.
 * [via]: the connection it came through ("" when it's yours). [gotAt]: when it reached this
 * device (what "new" goes by). A deleted one stays as a blank tombstone, so the delete spreads.
 */
data class Comment(
    val id: String,
    val thread: String,
    val text: String,
    val authorName: String,
    val mine: Boolean,
    val via: String = "",
    val at: Long,
    val updatedAt: Long = at,
    val deleted: Boolean = false,
    val gotAt: Long = at,
)

/**
 * Comments, kept in the profile's database (table `comment`), on your devices (device sync, "k:"
 * items) and with the people things are shared with (connection items "~c:<id>"):
 *
 * - On something of yours shared with a connection, you pass on every comment on it (yours, and
 *   those from everyone it's shared with), so everyone it's shared with sees the same thread.
 * - On something a connection shares with you, you send only yours.
 * - A comment only changes through the side it came from: nobody can edit someone else's.
 */
class Comments(private val context: Context) {
    private val db = Db.get(context)
    private val profile = Profiles.of(context)
    private val seen = SharedPrefs(db.core.prefs(profile, SEEN_NS))

    /** The thread for [c]: its connection's item for one you added, else its own id. */
    fun threadOf(c: Checkin): String = c.linkedFrom ?: c.id

    /** The thread for [item], shared with you by [l]. */
    fun threadOf(l: Link, item: Checkin): String = "${l.id}/${item.id}"

    /** Every comment, tombstones too. */
    fun all(): List<Comment> =
        db.read.query("comment", null, "profile_id = ?", arrayOf(profile), null, null, "created_at, id").rows { read(it) }

    /** The comments on [thread], oldest first (not the deleted ones). */
    fun on(thread: String): List<Comment> =
        db.read.query("comment", null, "profile_id = ? AND thread = ? AND deleted = 0", arrayOf(profile, thread), null, null, "created_at, id")
            .rows { read(it) }

    fun get(id: String): Comment? =
        db.read.query("comment", null, "profile_id = ? AND id = ?", arrayOf(profile, id), null, null, null).rows { read(it) }.firstOrNull()

    fun count(thread: String): Int = on(thread).size

    /** Someone else's comments on [thread] that reached this device since you last looked. */
    fun unread(thread: String): Int {
        val since = seen.getLong(thread, 0)
        return on(thread).count { !it.mine && it.gotAt > since }
    }

    /** You've seen [thread]'s comments (on this device). */
    fun markSeen(thread: String, now: Long = System.currentTimeMillis()) {
        seen.edit().putLong(thread, now).commit()
    }

    /** Adds your comment [text] on [thread]. */
    fun add(thread: String, text: String, now: Long = System.currentTimeMillis()): Comment? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val c = Comment(Store.newId() + Store.newId(), thread, t, myName(), mine = true, at = now, gotAt = now)
        put(c)
        return c
    }

    /** Changes your comment [id] to [text]. */
    fun edit(id: String, text: String, now: Long = System.currentTimeMillis()): Boolean {
        val c = get(id)?.takeIf { it.mine && !it.deleted } ?: return false
        val t = text.trim()
        if (t.isEmpty() || t == c.text) return false
        put(c.copy(text = t, updatedAt = maxOf(now, c.updatedAt + 1)))
        return true
    }

    /** Deletes your comment [id] (everyone who has it loses it too). */
    fun delete(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val c = get(id)?.takeIf { it.mine && !it.deleted } ?: return false
        put(c.copy(text = "", deleted = true, updatedAt = maxOf(now, c.updatedAt + 1)))
        return true
    }

    private fun myName(): String = Connections(context).myName.ifEmpty { Devices(context).name }

    private fun put(c: Comment) {
        db.tx { w ->
            w.insertWithOnConflict("comment", null, ContentValues().apply {
                put("profile_id", profile)
                put("id", c.id)
                put("thread", c.thread)
                put("text", c.text)
                put("author_name", c.authorName)
                putBool("mine", c.mine)
                put("via", c.via)
                put("created_at", c.at)
                put("updated_at", c.updatedAt)
                putBool("deleted", c.deleted)
                put("got_at", c.gotAt)
            }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun read(r: android.database.Cursor) = Comment(
        id = r.str("id"), thread = r.str("thread"), text = r.str("text"), authorName = r.str("author_name"),
        mine = r.bool("mine"), via = r.str("via"), at = r.long("created_at"), updatedAt = r.long("updated_at"),
        deleted = r.bool("deleted"), gotAt = r.long("got_at"),
    )

    // ------------------------------------------------------------ backups

    /** [thread]'s comments for a backup, oldest first: {id, text, name, mine, via, at, updatedAt}. */
    fun backup(thread: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        on(thread).forEach { c ->
            out.put(JSONObject().put("id", c.id).put("text", c.text).put("name", if (c.mine) myName() else c.authorName)
                .put("mine", c.mine).put("via", c.via).put("at", c.at).put("updatedAt", c.updatedAt))
        }
        return out
    }

    /**
     * Brings a backup's comments ([list], from [backup]) onto [thread]: added, or updated where the
     * file's is newer. [keepIds] false (a copy, on another thread) gives them new ids. They don't
     * count as new. Returns how many it wrote.
     */
    fun restore(thread: String, list: org.json.JSONArray, keepIds: Boolean, now: Long = System.currentTimeMillis()): Int {
        var n = 0
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val text = o.optString("text").trim().take(MAX_LENGTH)
            val fileId = o.optString("id")
            if (text.isEmpty() || fileId.isEmpty()) continue
            val at = o.optLong("at", now)
            val c = Comment(if (keepIds) fileId else Store.newId() + Store.newId(), thread, text, o.optString("name").take(100),
                mine = o.optBoolean("mine"), via = o.optString("via"), at = at, updatedAt = o.optLong("updatedAt", at), gotAt = at)
            val cur = get(c.id)
            if (cur != null && (cur.thread != thread || cur.updatedAt >= c.updatedAt)) continue
            put(c.copy(gotAt = cur?.gotAt ?: at))
            n++
        }
        if (n > 0) markSeen(thread, maxOf(now, seen.getLong(thread, 0)))
        return n
    }

    // ------------------------------------------------------------ your devices

    /** Every comment, for your other devices: "k:<id>". */
    fun deviceItems(): Map<String, String> = all().associate { "$DEVICE_PREFIX${it.id}" to toJson(it).toString() }

    /**
     * Takes in your other devices' comments ([items]): the later change of each wins. Returns
     * the ones new here written by someone else (to tell you about); null when nothing changed.
     */
    fun takeDeviceItems(items: Map<String, String>, now: Long = System.currentTimeMillis()): List<Comment>? {
        var changed = false
        val news = mutableListOf<Comment>()
        val store = Store(context)
        val gone = store.deleted.keys
        items.filterKeys { it.startsWith(DEVICE_PREFIX) }.forEach { (_, text) ->
            val c = runCatching { fromJson(JSONObject(text)) }.getOrNull() ?: return@forEach
            // On something of yours that's been deleted (its comments went with it).
            if (c.thread in gone && store.checkin(c.thread) == null) return@forEach
            val cur = get(c.id)
            if (cur != null && cur.updatedAt >= c.updatedAt) return@forEach
            put(c.copy(gotAt = cur?.gotAt ?: now))
            changed = true
            if (cur == null && !c.mine && !c.deleted) news += c
        }
        return if (changed) news else null
    }

    // ------------------------------------------------------------ connections

    /**
     * What [l] gets: every comment on your things shared with it ([mine]: your check-ins now),
     * and yours on what it shares with you.
     */
    fun linkItems(l: Link, mine: List<Checkin>): Map<String, String> {
        val sharedIds = mine.filter { l.id in it.sharedWith && !it.isLinked }.map { it.id }.toSet()
        val theirs = "${l.id}/"
        val out = LinkedHashMap<String, String>()
        for (c in all()) {
            val o = when {
                c.thread in sharedIds -> JSONObject().put("on", c.thread).put("item", ITEM_SENDERS)
                c.mine && c.thread.startsWith(theirs) -> JSONObject().put("on", c.thread.removePrefix(theirs)).put("item", ITEM_YOURS)
                else -> continue
            }
            o.put("name", if (c.mine) myName() else c.authorName).put("text", c.text).put("at", c.at).put("updatedAt", c.updatedAt)
            if (c.deleted) o.put("deleted", true)
            out["$LINK_PREFIX${c.id}"] = o.toString()
        }
        return out
    }

    /**
     * Takes in the comments [l] sends ([got], its items): on its own things, and on yours that are
     * shared with it ([mine]: your check-ins). Only ones that came from [l] can change. Returns the
     * new ones (to tell you about); null when nothing changed.
     */
    fun takeLinkItems(l: Link, got: Map<String, String>, mine: List<Checkin>, now: Long = System.currentTimeMillis()): List<Comment>? {
        val sharedIds = mine.filter { l.id in it.sharedWith && !it.isLinked }.map { it.id }.toSet()
        var changed = false
        val news = mutableListOf<Comment>()
        got.filterKeys { it.startsWith(LINK_PREFIX) }.forEach { (k, text) ->
            val id = k.removePrefix(LINK_PREFIX)
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return@forEach
            val on = o.optString("on")
            if (on.isEmpty() || id.isEmpty()) return@forEach
            val thread = when (o.optString("item")) {
                ITEM_SENDERS -> "${l.id}/$on"
                ITEM_YOURS -> on.takeIf { it in sharedIds } ?: return@forEach // only what you share with them
                else -> return@forEach
            }
            val cur = get(id)
            if (cur != null && (cur.mine || cur.via != l.id || cur.thread != thread)) return@forEach
            val updatedAt = o.optLong("updatedAt", o.optLong("at"))
            if (cur != null && cur.updatedAt >= updatedAt) return@forEach
            val deleted = o.optBoolean("deleted")
            val c = Comment(id, thread, if (deleted) "" else o.optString("text").take(MAX_LENGTH), o.optString("name").take(100),
                mine = false, via = l.id, at = o.optLong("at"), updatedAt = updatedAt, deleted = deleted, gotAt = cur?.gotAt ?: now)
            put(c)
            changed = true
            if (cur == null && !deleted) news += c
        }
        return if (changed) news else null
    }

    /** What [thread] is on, by name (for a notification), or null. */
    fun titleOf(thread: String): String? {
        val store = Store(context)
        store.checkin(thread)?.let { return it.name }
        store.checkins.firstOrNull { it.linkedFrom == thread }?.let { return it.name }
        val linkId = thread.substringBefore('/', "")
        val l = Connections(context).get(linkId) ?: return null
        return Connections(context).shared(l).firstOrNull { it.id == thread.substringAfter('/') }?.name
    }

    companion object {
        const val DEVICE_PREFIX = "k:"
        const val LINK_PREFIX = "~c:"
        /** On the sender's own item / on the receiver's. */
        private const val ITEM_SENDERS = "sender"
        private const val ITEM_YOURS = "you"
        private const val SEEN_NS = "comments-seen"
        const val MAX_LENGTH = 4000

        fun toJson(c: Comment): JSONObject = JSONObject().put("id", c.id).put("thread", c.thread).put("text", c.text)
            .put("name", c.authorName).put("mine", c.mine).put("via", c.via).put("at", c.at).put("updatedAt", c.updatedAt)
            .apply { if (c.deleted) put("deleted", true) }

        fun fromJson(o: JSONObject): Comment = Comment(
            id = o.getString("id"), thread = o.getString("thread"), text = o.optString("text"), authorName = o.optString("name"),
            mine = o.optBoolean("mine"), via = o.optString("via"), at = o.optLong("at"),
            updatedAt = o.optLong("updatedAt", o.optLong("at")), deleted = o.optBoolean("deleted"),
        )
    }
}

/**
 * "💬 Comment" (none yet), "💬 3" or "💬 3 · 1 new": opens [thread]'s comments ([title]: what they're on).
 * Tagged "comments:<key>".
 */
fun Context.commentsButton(thread: String, title: String, key: String): View {
    val comments = Comments(this)
    val n = comments.count(thread)
    val new = comments.unread(thread)
    val text = when {
        n == 0 -> "💬 Comment"
        new > 0 -> "💬 $n · $new new"
        else -> "💬 $n"
    }
    return textButton(text, if (new > 0) colorOf(R.color.primary) else null) {
        startActivity(CommentsActivity.intent(this, thread, title))
    }.apply {
        tag = "comments:$key"
        contentDescription = if (n == 0) "Comment" else (if (n == 1) "1 comment" else "$n comments") + if (new > 0) ", $new new" else ""
    }
}

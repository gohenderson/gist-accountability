package dev.gist.checkin

import org.json.JSONArray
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
 *
 * [myName] is your name as others see it on your comments (the app's: your connections' name,
 * else this device's). On Android, `Comments(context)` makes one for the context's profile.
 */
class Comments(
    private val db: GistDb,
    private val profile: String,
    private val myName: () -> String,
    private val clock: Clock = Clock.SYSTEM,
    /** A new comment's id (tests give their own). */
    private val newId: () -> String = { Store.newId() + Store.newId() },
) {
    private val seen = db.prefs(profile, SEEN_NS)
    private val store get() = Store(db, profile, clock)

    /** Your name, as your comments are signed. */
    internal fun myNameNow(): String = myName()

    /** The thread for [c]: its connection's item for one you added, else its own id. */
    fun threadOf(c: Checkin): String = c.linkedFrom ?: c.id

    /** The thread for [item], shared with you by connection [linkId]. */
    fun threadOf(linkId: String, item: Checkin): String = "$linkId/${item.id}"

    // Each call runs in the Kotlin core, the Go core or both (GoCore, piece COMMENTS); the Go
    // core gets the same request (shared/core commands, "comments.…") and the same new ids and
    // time, so both write the same rows.

    private fun request(call: String, args: JSONObject): String =
        JSONObject().put("call", "comments.$call").put("args", args.put("profile", profile)).toString()

    private fun usesGo() = GoCore.go != null && GoCore.useFor(GoCore.COMMENTS) != GoCore.Use.KOTLIN

    /** A call that only reads. */
    private fun <T> read(call: String, args: () -> JSONObject, kotlin: () -> T, decode: (String) -> T): T {
        if (!usesGo()) return kotlin()
        return db.tx { w ->
            val req = request(call, args())
            GoCore.pick(GoCore.COMMENTS, { req }, kotlin) { g -> decode(g.run(w, req)) }
        }
    }

    /** A call that writes: one transaction, compared row by row (see [GoCore.pickWrite]). */
    private fun <T> write(call: String, args: () -> JSONObject, kotlin: () -> T, decode: (String) -> T): T = db.tx { w ->
        if (!usesGo()) return@tx kotlin()
        val req = request(call, args())
        GoCore.pickWrite(GoCore.COMMENTS, w, { req }, { snapshot(it) }, kotlin) { g -> decode(g.run(w, req)) }
    }

    /** This profile's comment and pending_effect rows, for comparing the two cores' writes. */
    private fun snapshot(w: SqlTx): String {
        val comments = w.queryTyped("SELECT * FROM comment WHERE profile_id = ? ORDER BY id", profile)
        val effects = w.queryTyped("SELECT * FROM pending_effect WHERE profile_id = ? ORDER BY kind, key", profile).map { r ->
            r.entries().mapValues { (k, v) -> if (k == "payload" && v is String && v.isNotEmpty()) runCatching { JSONObject(v).toString() }.getOrDefault(v) else v }
        }
        return (comments.map { it.entries() } + effects).joinToString("\n")
    }

    /** Every comment, tombstones too. */
    fun all(): List<Comment> = read("all", { JSONObject() }, { allKotlin() }) { list(it) }

    private fun allKotlin(): List<Comment> =
        db.sql.query("SELECT * FROM comment WHERE profile_id = ? ORDER BY created_at, id", profile).map { read(it) }

    /** The comments on [thread], oldest first (not the deleted ones). */
    fun on(thread: String): List<Comment> = read("on", { JSONObject().put("thread", thread) }, {
        db.sql.query("SELECT * FROM comment WHERE profile_id = ? AND thread = ? AND deleted = 0 ORDER BY created_at, id", profile, thread)
            .map { read(it) }
    }) { list(it) }

    fun get(id: String): Comment? = read("get", { JSONObject().put("id", id) }, { getKotlin(id) }) { one(it) }

    private fun getKotlin(id: String): Comment? =
        db.sql.query("SELECT * FROM comment WHERE profile_id = ? AND id = ?", profile, id).firstOrNull()?.let { read(it) }

    fun count(thread: String): Int = on(thread).size

    /** Someone else's comments on [thread] that reached this device since you last looked. */
    fun unread(thread: String): Int {
        val since = seen.getLong(thread, 0)
        return on(thread).count { !it.mine && it.gotAt > since }
    }

    /** You've seen [thread]'s comments (on this device). */
    fun markSeen(thread: String, now: Long = clock.now()) {
        seen.edit().putLong(thread, now).commit()
    }

    /** Adds your comment [text] on [thread]. */
    fun add(thread: String, text: String, now: Long = clock.now()): Comment? {
        val id = newId()
        val name = myName()
        return write("add", { JSONObject().put("thread", thread).put("text", text).put("id", id).put("name", name).put("now", now) }, {
            val t = text.trim()
            if (t.isEmpty()) null
            else Comment(id, thread, t, name, mine = true, at = now, gotAt = now).also { put(it) }
        }) { one(it) }
    }

    /** Changes your comment [id] to [text]. */
    fun edit(id: String, text: String, now: Long = clock.now()): Boolean =
        write("edit", { JSONObject().put("id", id).put("text", text).put("now", now) }, {
            val c = getKotlin(id)?.takeIf { it.mine && !it.deleted }
            val t = text.trim()
            if (c == null || t.isEmpty() || t == c.text) false
            else {
                put(c.copy(text = t, updatedAt = maxOf(now, c.updatedAt + 1)))
                true
            }
        }) { it.toBooleanStrict() }

    /** Deletes your comment [id] (everyone who has it loses it too). */
    fun delete(id: String, now: Long = clock.now()): Boolean =
        write("delete", { JSONObject().put("id", id).put("now", now) }, {
            val c = getKotlin(id)?.takeIf { it.mine && !it.deleted }
            if (c == null) false
            else {
                put(c.copy(text = "", deleted = true, updatedAt = maxOf(now, c.updatedAt + 1)))
                true
            }
        }) { it.toBooleanStrict() }

    private fun put(c: Comment) {
        db.tx { w ->
            w.insert("comment", mapOf(
                "profile_id" to profile, "id" to c.id, "thread" to c.thread, "text" to c.text, "author_name" to c.authorName,
                "mine" to bit(c.mine), "via" to c.via, "created_at" to c.at, "updated_at" to c.updatedAt,
                "deleted" to bit(c.deleted), "got_at" to c.gotAt,
            ), replace = true)
        }
    }

    private fun read(r: Row) = Comment(
        id = r.str("id"), thread = r.str("thread"), text = r.str("text"), authorName = r.str("author_name"),
        mine = r.bool("mine"), via = r.str("via"), at = r.long("created_at"), updatedAt = r.long("updated_at"),
        deleted = r.bool("deleted"), gotAt = r.long("got_at"),
    )

    // ------------------------------------------------------------ backups

    /** [thread]'s comments for a backup, oldest first: {id, text, name, mine, via, at, updatedAt}. */
    fun backup(thread: String): JSONArray {
        val out = JSONArray()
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
    fun restore(thread: String, list: JSONArray, keepIds: Boolean, now: Long = clock.now()): Int {
        val newIds = if (keepIds) emptyList() else List(list.length()) { newId() }
        val n = write("restore", {
            JSONObject().put("thread", thread).put("list", list).put("keepIds", keepIds).put("newIds", JSONArray(newIds)).put("now", now)
        }, { restoreKotlin(thread, list, keepIds, newIds, now) }) { it.toInt() }
        if (n > 0) markSeen(thread, maxOf(now, seen.getLong(thread, 0)))
        return n
    }

    private fun restoreKotlin(thread: String, list: JSONArray, keepIds: Boolean, newIds: List<String>, now: Long): Int {
        var n = 0
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val text = o.optString("text").trim().take(MAX_LENGTH)
            val fileId = o.optString("id")
            if (text.isEmpty() || fileId.isEmpty()) continue
            val at = o.optLong("at", now)
            val c = Comment(if (keepIds) fileId else newIds[i], thread, text, o.optString("name").take(100),
                mine = o.optBoolean("mine"), via = o.optString("via"), at = at, updatedAt = o.optLong("updatedAt", at), gotAt = at)
            val cur = getKotlin(c.id)
            if (cur != null && (cur.thread != thread || cur.updatedAt >= c.updatedAt)) continue
            put(c.copy(gotAt = cur?.gotAt ?: at))
            n++
        }
        return n
    }

    // ------------------------------------------------------------ your devices

    /** Every comment, for your other devices: "k:<id>". */
    fun deviceItems(): Map<String, String> = all().associate { "$DEVICE_PREFIX${it.id}" to toJson(it).toString() }

    /**
     * Takes in your other devices' comments ([items]): the later change of each wins. Someone
     * else's new ones get a notification (an effect: [Effects.run] shows it). Returns them; null
     * when nothing changed.
     */
    fun takeDeviceItems(items: Map<String, String>, now: Long = clock.now()): List<Comment>? {
        val store = this.store
        val gone = store.deleted.keys.filter { store.checkin(it) == null }.toSet()
        val mine = items.filterKeys { it.startsWith(DEVICE_PREFIX) }
        return write("takeDeviceItems", {
            JSONObject().put("items", pairs(mine)).put("gone", JSONArray(gone.toList())).put("now", now)
        }, {
            var changed = false
            val news = mutableListOf<Comment>()
            mine.forEach { (_, text) ->
                val c = runCatching { fromJson(JSONObject(text)) }.getOrNull() ?: return@forEach
                // On something of yours that's been deleted (its comments went with it).
                if (c.thread in gone) return@forEach
                val cur = getKotlin(c.id)
                if (cur != null && cur.updatedAt >= c.updatedAt) return@forEach
                put(c.copy(gotAt = cur?.gotAt ?: now))
                changed = true
                if (cur == null && !c.mine && !c.deleted) news += c.copy(gotAt = now)
            }
            notify(news, now)
            if (changed) news.toList() else null
        }) { taken(it) }
    }

    // ------------------------------------------------------------ connections

    /**
     * What connection [linkId] gets: every comment on your things shared with it ([mine]: your
     * check-ins now), and yours on what it shares with you.
     */
    fun linkItems(linkId: String, mine: List<Checkin>): Map<String, String> {
        val sharedIds = mine.filter { linkId in it.sharedWith && !it.isLinked }.map { it.id }
        val name = myName()
        return read<Map<String, String>>("linkItems", { JSONObject().put("linkId", linkId).put("shared", JSONArray(sharedIds)).put("myName", name) }, {
            val shared = sharedIds.toSet()
            val theirs = "$linkId/"
            val out = LinkedHashMap<String, String>()
            for (c in allKotlin()) {
                val o = when {
                    c.thread in shared -> JSONObject().put("on", c.thread).put("item", ITEM_SENDERS)
                    c.mine && c.thread.startsWith(theirs) -> JSONObject().put("on", c.thread.removePrefix(theirs)).put("item", ITEM_YOURS)
                    else -> continue
                }
                o.put("name", if (c.mine) name else c.authorName).put("text", c.text).put("at", c.at).put("updatedAt", c.updatedAt)
                if (c.deleted) o.put("deleted", true)
                out["$LINK_PREFIX${c.id}"] = o.toString()
            }
            out
        }) { answer ->
            val a = JSONArray(answer)
            val out = LinkedHashMap<String, String>()
            for (i in 0 until a.length()) a.getJSONObject(i).let { out[it.getString("key")] = it.getJSONObject("item").toString() }
            out
        }
    }

    /**
     * Takes in the comments connection [linkId] sends ([got], its items): on its own things, and on
     * yours that are shared with it ([mine]: your check-ins). Only ones that came from it can
     * change. New ones get a notification (an effect: [Effects.run] shows it). Returns them; null
     * when nothing changed.
     */
    fun takeLinkItems(linkId: String, got: Map<String, String>, mine: List<Checkin>, now: Long = clock.now()): List<Comment>? {
        val sharedIds = mine.filter { linkId in it.sharedWith && !it.isLinked }.map { it.id }
        val items = got.filterKeys { it.startsWith(LINK_PREFIX) }
        return write("takeLinkItems", {
            JSONObject().put("linkId", linkId).put("items", pairs(items)).put("shared", JSONArray(sharedIds)).put("now", now)
        }, {
            val shared = sharedIds.toSet()
            var changed = false
            val news = mutableListOf<Comment>()
            items.forEach { (k, text) ->
                val id = k.removePrefix(LINK_PREFIX)
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return@forEach
                val on = o.optString("on")
                if (on.isEmpty() || id.isEmpty()) return@forEach
                val thread = when (o.optString("item")) {
                    ITEM_SENDERS -> "$linkId/$on"
                    ITEM_YOURS -> on.takeIf { it in shared } ?: return@forEach // only what you share with them
                    else -> return@forEach
                }
                val cur = getKotlin(id)
                if (cur != null && (cur.mine || cur.via != linkId || cur.thread != thread)) return@forEach
                val updatedAt = o.optLong("updatedAt", o.optLong("at"))
                if (cur != null && cur.updatedAt >= updatedAt) return@forEach
                val deleted = o.optBoolean("deleted")
                val c = Comment(id, thread, if (deleted) "" else o.optString("text").take(MAX_LENGTH), o.optString("name").take(100),
                    mine = false, via = linkId, at = o.optLong("at"), updatedAt = updatedAt, deleted = deleted, gotAt = cur?.gotAt ?: now)
                put(c)
                changed = true
                if (cur == null && !deleted) news += c
            }
            notify(news, now)
            if (changed) news.toList() else null
        }) { taken(it) }
    }

    /** A notification for each thread with [news], in the order they came. */
    private fun notify(news: List<Comment>, now: Long) {
        if (news.isEmpty()) return
        db.tx { w -> news.groupBy { it.thread }.forEach { (thread, list) -> Effects.notifyComments(w, profile, thread, list.map { it.id }, now) } }
    }

    private fun pairs(items: Map<String, String>) = JSONArray().apply { items.forEach { (k, v) -> put(JSONArray().put(k).put(v)) } }

    private fun list(answer: String): List<Comment> = JSONArray(answer).let { a -> (0 until a.length()).map { record(a.getJSONObject(it)) } }

    private fun one(answer: String): Comment? = if (answer.trim() == "null") null else record(JSONObject(answer))

    private fun taken(answer: String): List<Comment>? = JSONObject(answer).let { o ->
        if (!o.getBoolean("changed")) null else list(o.getJSONArray("news").toString())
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

        /** A comment as the Go core answers it: [toJson]'s fields and gotAt. */
        fun record(o: JSONObject): Comment = fromJson(o).copy(gotAt = o.getLong("gotAt"))

        /** [c] as the Go core answers it (every field). */
        fun recordJson(c: Comment): JSONObject = toJson(c).put("deleted", c.deleted).put("gotAt", c.gotAt)

        fun fromJson(o: JSONObject): Comment = Comment(
            id = o.getString("id"), thread = o.getString("thread"), text = o.optString("text"), authorName = o.optString("name"),
            mine = o.optBoolean("mine"), via = o.optString("via"), at = o.optLong("at"),
            updatedAt = o.optLong("updatedAt", o.optLong("at")), deleted = o.optBoolean("deleted"),
        )
    }
}

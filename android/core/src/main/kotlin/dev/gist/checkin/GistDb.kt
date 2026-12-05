package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Gist's database: one SQLite file (gist.db) for every profile, on whatever SQLite the app
 * gives it ([Sql]). Each table's rows carry their profile's id; deleting a profile deletes its
 * rows ([deleteProfile]).
 *
 * - Check-ins and tasks are rows, with their triggers, steps, questions and who they're
 *   shared with in their own tables (deleted with the check-in).
 * - Results are a row per check-in, day and time, with a row per answer. They aren't tied to
 *   the check-in (no foreign key): history can arrive from your other devices before the
 *   check-in does, and outlives deleting it until you delete it too.
 * - Settings, and the bookkeeping for syncing (connections, devices, the Gist folder, place
 *   watches), are typed key-value rows, read through [prefs].
 *
 * The app opens the file, runs [create] or [upgrade] when it's new or older (Android: its
 * SQLiteOpenHelper), and keeps one [GistDb] for the process: the caches below are shared.
 */
class GistDb(val sql: Sql) {

    /** Runs [block] in a write transaction (see [Sql.tx]). */
    fun <T> tx(block: (SqlTx) -> T): T = sql.tx(block)

    // ------------------------------------------------------------ caches

    /** Each profile's check-ins as last read or written (every write goes through Store). */
    internal val checkinCache = HashMap<String, List<Checkin>>()

    /** Settings' values, by profile and name ([DbPrefs]). */
    internal val prefsCache = HashMap<Pair<String, String>, MutableMap<String, Any>>()

    /** Forgets profile [profile]'s cached settings under [ns] (after a call wrote them directly). */
    fun forgetPrefs(profile: String, ns: String) = synchronized(sql.lock) { prefsCache.remove(profile to ns) }

    fun clearCaches() = synchronized(sql.lock) {
        checkinCache.clear()
        prefsCache.clear()
    }

    /** Profile [profile]'s settings under [name] (say "gist-links"). */
    fun prefs(profile: String, name: String): Prefs = DbPrefs(this, profile, name)

    /** A device-wide value (which profile you're on, access to the Gist folder). */
    fun state(key: String): String? =
        ProfileCalls.read(this, "state.get", JSONObject().put("key", key), { stateKotlin(sql, key) }) {
            JSONArray("[$it]").let { a -> if (a.isNull(0)) null else a.getString(0) }
        }

    fun setState(key: String, value: String?) {
        ProfileCalls.write(this, "state.set", JSONObject().put("key", key).put("value", value ?: JSONObject.NULL)) { w ->
            setStateKotlin(w, key, value)
        }
    }

    /** Deletes everything profile [id] keeps here. */
    fun deleteProfile(id: String) = synchronized(sql.lock) {
        ProfileCalls.write(this, "profiles.delete", JSONObject().put("profileId", id)) { w ->
            PROFILE_TABLES.forEach { w.delete(it, "profile_id = ?", id) }
            w.delete("profile", "id = ?", id)
        }
        clearCaches()
    }

    companion object {
        const val NAME = "gist.db"
        const val VERSION = 4

        /** The first profile: Gist's original storage. */
        const val DEFAULT_PROFILE = ""
        const val DEFAULT_PROFILE_NAME = "Personal"

        /** A new database: the tables, and the first profile. */
        fun create(w: SqlTx) {
            SCHEMA.forEach { w.exec(it) }
            w.insert("profile", mapOf("id" to DEFAULT_PROFILE, "name" to DEFAULT_PROFILE_NAME, "position" to 0))
        }

        /** Brings a database from [oldVersion] up to [VERSION] (shared/db/README.md). */
        fun upgrade(w: SqlTx, oldVersion: Int) {
            // Version 2: notes ("is_note") and a check-in's note ("note_id").
            if (oldVersion < 2) {
                w.exec("ALTER TABLE checkin ADD COLUMN is_note INTEGER NOT NULL DEFAULT 0")
                w.exec("ALTER TABLE checkin ADD COLUMN note_id TEXT")
            }
            // Version 3: comments.
            if (oldVersion < 3) COMMENTS.forEach { w.exec(it) }
            // Version 4: effects the app still has to carry out.
            if (oldVersion < 4) EFFECTS.forEach { w.exec(it) }
        }

        /** A device-wide value as the Kotlin core reads it. */
        fun stateKotlin(sql: Sql, key: String): String? =
            sql.query("SELECT value FROM app_state WHERE key = ?", key).firstOrNull()?.strOrNull("value")

        fun setStateKotlin(w: SqlTx, key: String, value: String?) {
            if (value == null) w.delete("app_state", "key = ?", key)
            else w.insert("app_state", mapOf("key" to key, "value" to value), replace = true)
        }

        /** Tables whose rows go with a parent's (by foreign key), each with a profile_id too. */
        val CHILD_TABLES = listOf("checkin_trigger", "step", "question", "checkin_share", "answer")

        /** The tables with a profile_id column (child rows go with their parents). */
        val PROFILE_TABLES = listOf("checkin", "slot_result", "pending", "deleted_item", "setting", "comment", "pending_effect")

        /** Comments on check-ins, tasks and notes (Comments.kt): not tied to them, like results. */
        val COMMENTS = listOf(
            """CREATE TABLE comment (
                profile_id TEXT NOT NULL,
                id TEXT NOT NULL,
                thread TEXT NOT NULL,
                text TEXT NOT NULL,
                author_name TEXT NOT NULL DEFAULT '',
                mine INTEGER NOT NULL,
                via TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0,
                got_at INTEGER NOT NULL,
                PRIMARY KEY (profile_id, id))""",
            "CREATE INDEX comment_thread ON comment (profile_id, thread)",
        )

        /**
         * Effects a command asked for that the app hasn't carried out yet (Effects.kt; shared/core
         * CONTRACT.md, "Effects"): one row per thing to bring up to date, so writing it again
         * replaces it and raises seq.
         */
        val EFFECTS = listOf(
            """CREATE TABLE pending_effect (
                profile_id TEXT NOT NULL,
                kind TEXT NOT NULL,
                key TEXT NOT NULL,
                seq INTEGER NOT NULL,
                payload TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                failures INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (profile_id, kind, key))""",
        )

        val SCHEMA = listOf(
            """CREATE TABLE profile (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                position INTEGER NOT NULL)""",
            """CREATE TABLE app_state (
                key TEXT PRIMARY KEY,
                value TEXT)""",
            // Settings and sync bookkeeping. type: i(nt) l(ong) b(oolean) f(loat) s(tring) set
            """CREATE TABLE setting (
                profile_id TEXT NOT NULL,
                ns TEXT NOT NULL,
                key TEXT NOT NULL,
                type TEXT NOT NULL,
                value TEXT,
                PRIMARY KEY (profile_id, ns, key))""",
            """CREATE TABLE checkin (
                profile_id TEXT NOT NULL,
                id TEXT NOT NULL,
                position INTEGER NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('checkin', 'task')),
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL,
                about_yesterday INTEGER NOT NULL,
                commitment TEXT NOT NULL,
                alert TEXT NOT NULL CHECK (alert IN ('sound', 'vibrate', 'quiet')),
                sound_uri TEXT,
                sound_title TEXT NOT NULL DEFAULT '',
                snooze_minutes INTEGER NOT NULL,
                voice_source TEXT NOT NULL,
                voice_text TEXT NOT NULL DEFAULT '',
                voice_headphones_only INTEGER NOT NULL,
                repeat_kind TEXT NOT NULL,
                repeat_days INTEGER NOT NULL DEFAULT 0,
                repeat_date TEXT,
                background_kind TEXT NOT NULL,
                background_interval_sec INTEGER NOT NULL,
                background_caption TEXT NOT NULL DEFAULT '',
                time_commitment TEXT NOT NULL DEFAULT '',
                follows_up_id TEXT,
                assignee TEXT NOT NULL DEFAULT '',
                done_at INTEGER,
                done_by TEXT,
                backlog_at INTEGER,
                linked_from TEXT,
                linked_assignee TEXT NOT NULL DEFAULT '',
                linked_gone INTEGER NOT NULL DEFAULT 0,
                linked_done_at INTEGER,
                updated_at INTEGER,
                is_note INTEGER NOT NULL DEFAULT 0,
                note_id TEXT,
                PRIMARY KEY (profile_id, id))""",
            """CREATE TABLE checkin_trigger (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                kind TEXT NOT NULL,
                hour INTEGER,
                minute INTEGER,
                repeat_kind TEXT,
                repeat_days INTEGER,
                repeat_date TEXT,
                where_mode TEXT NOT NULL,
                place_name TEXT,
                place_lat REAL,
                place_lon REAL,
                place_radius_m INTEGER,
                window_start_min INTEGER,
                window_end_min INTEGER,
                once_per_day INTEGER NOT NULL,
                min_run_minutes INTEGER NOT NULL,
                PRIMARY KEY (profile_id, checkin_id, position),
                FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)""",
            """CREATE TABLE step (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                id TEXT NOT NULL,
                kind TEXT NOT NULL,
                math_count INTEGER NOT NULL,
                math_level INTEGER NOT NULL,
                scan_code TEXT,
                scan_label TEXT NOT NULL DEFAULT '',
                pick_count INTEGER NOT NULL,
                PRIMARY KEY (profile_id, checkin_id, position),
                FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)""",
            """CREATE TABLE question (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                step_position INTEGER NOT NULL,
                position INTEGER NOT NULL,
                id TEXT NOT NULL,
                text TEXT NOT NULL,
                type TEXT NOT NULL,
                yes_is_good INTEGER NOT NULL,
                PRIMARY KEY (profile_id, checkin_id, step_position, position),
                FOREIGN KEY (profile_id, checkin_id, step_position) REFERENCES step (profile_id, checkin_id, position) ON DELETE CASCADE)""",
            """CREATE TABLE checkin_share (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                connection_id TEXT NOT NULL,
                PRIMARY KEY (profile_id, checkin_id, connection_id),
                FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE)""",
            // extra: any fields of a result this version doesn't know (from a newer app on
            // another device), kept so they go back out unchanged.
            """CREATE TABLE slot_result (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                day TEXT NOT NULL,
                time TEXT NOT NULL,
                status TEXT NOT NULL,
                early INTEGER NOT NULL DEFAULT 0,
                soft INTEGER NOT NULL DEFAULT 0,
                rang_at INTEGER,
                took_start_s INTEGER,
                took_steps_s INTEGER,
                changed_at INTEGER,
                extra TEXT,
                PRIMARY KEY (profile_id, checkin_id, day, time))""",
            "CREATE INDEX slot_result_day ON slot_result (profile_id, day)",
            """CREATE TABLE answer (
                profile_id TEXT NOT NULL,
                checkin_id TEXT NOT NULL,
                day TEXT NOT NULL,
                time TEXT NOT NULL,
                question_id TEXT NOT NULL,
                yes_no INTEGER,
                value TEXT,
                PRIMARY KEY (profile_id, checkin_id, day, time, question_id),
                FOREIGN KEY (profile_id, checkin_id, day, time) REFERENCES slot_result (profile_id, checkin_id, day, time) ON DELETE CASCADE)""",
            """CREATE TABLE pending (
                profile_id TEXT NOT NULL,
                seq INTEGER NOT NULL,
                checkin_id TEXT NOT NULL,
                day TEXT NOT NULL,
                time TEXT NOT NULL,
                practice INTEGER NOT NULL,
                PRIMARY KEY (profile_id, checkin_id, day, time, practice))""",
            """CREATE TABLE deleted_item (
                profile_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                deleted_at INTEGER NOT NULL,
                PRIMARY KEY (profile_id, item_id))""",
        ) + COMMENTS + EFFECTS
    }
}

/**
 * Settings, as the app reads and writes them: typed values under keys, the way Android's
 * SharedPreferences works (the app's settings code was written against it, and Android's
 * adapter is a thin wrapper). Writes go straight to the database: commit() writes now.
 */
interface Prefs {
    fun getAll(): Map<String, Any>
    fun getString(key: String, defValue: String?): String?
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getFloat(key: String, defValue: Float): Float
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
    }
}

/**
 * Settings and sync bookkeeping of one profile, under one name (say "gist-links"), kept in the
 * database's setting table. Values are cached in memory (shared by every instance in the
 * process, in [GistDb]) and written straight through.
 */
class DbPrefs(private val db: GistDb, private val profile: String, private val ns: String) : Prefs {
    private val lock get() = db.sql.lock

    private fun values(): MutableMap<String, Any> = synchronized(lock) {
        db.prefsCache.getOrPut(profile to ns) { Settings(db, profile, ns).load() }
    }

    override fun getAll(): Map<String, Any> = synchronized(lock) { HashMap(values()) }

    override fun getString(key: String, defValue: String?): String? =
        synchronized(lock) { values()[key] as? String ?: defValue }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        synchronized(lock) { (values()[key] as? Set<String>)?.toSet() ?: defValues }

    override fun getInt(key: String, defValue: Int): Int = synchronized(lock) { (values()[key] as? Int) ?: defValue }
    override fun getLong(key: String, defValue: Long): Long = synchronized(lock) { (values()[key] as? Long) ?: defValue }
    override fun getFloat(key: String, defValue: Float): Float = synchronized(lock) { (values()[key] as? Float) ?: defValue }
    override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(lock) { (values()[key] as? Boolean) ?: defValue }
    override fun contains(key: String): Boolean = synchronized(lock) { values().containsKey(key) }

    override fun edit(): Prefs.Editor = Editor()

    private inner class Editor : Prefs.Editor {
        private val puts = LinkedHashMap<String, Any?>() // null: remove
        private var clear = false

        private fun set(key: String, value: Any?): Prefs.Editor {
            puts[key] = value
            return this
        }

        override fun putString(key: String, value: String?) = set(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = set(key, values?.toSet())
        override fun putInt(key: String, value: Int) = set(key, value)
        override fun putLong(key: String, value: Long) = set(key, value)
        override fun putFloat(key: String, value: Float) = set(key, value)
        override fun putBoolean(key: String, value: Boolean) = set(key, value)
        override fun remove(key: String) = set(key, null)
        override fun clear(): Prefs.Editor {
            clear = true
            return this
        }

        override fun commit(): Boolean {
            synchronized(lock) {
                val cache = values()
                Settings(db, profile, ns).commit(clear, puts)
                if (clear) cache.clear()
                puts.forEach { (k, v) -> if (v == null) cache.remove(k) else cache[k] = v }
            }
            return true
        }
    }

    companion object {
        /** Writes one value (replacing any). Used by the import from the old preferences files too. */
        fun write(w: SqlTx, profile: String, ns: String, key: String, value: Any) {
            val (type, text) = when (value) {
                is Int -> "i" to value.toString()
                is Long -> "l" to value.toString()
                is Boolean -> "b" to (if (value) "1" else "0")
                is Float -> "f" to value.toString()
                is String -> "s" to value
                is Set<*> -> "set" to JSONArray(value.map { it.toString() }.sorted()).toString()
                else -> throw IllegalArgumentException("Can't keep a ${value::class.java.simpleName} in settings")
            }
            w.insert("setting", mapOf("profile_id" to profile, "ns" to ns, "key" to key, "type" to type, "value" to text), replace = true)
        }

        /** The namespace's values as the Kotlin core reads them (see [Settings]). */
        fun load(sql: Sql, profile: String, ns: String): MutableMap<String, Any> {
            val out = HashMap<String, Any>()
            sql.query("SELECT key, type, value FROM setting WHERE profile_id = ? AND ns = ?", profile, ns).forEach { c ->
                val key = c.str("key")
                val text = c.strOrNull("value") ?: return@forEach
                val v: Any? = when (c.str("type")) {
                    "i" -> text.toIntOrNull()
                    "l" -> text.toLongOrNull()
                    "b" -> text == "1"
                    "f" -> text.toFloatOrNull()
                    "s" -> text
                    "set" -> runCatching { JSONArray(text).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }.getOrNull()
                    else -> null
                }
                if (v != null) out[key] = v
            }
            return out
        }
    }
}

package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/** A profile: an entirely separate setup on one phone (say Personal and Work). */
data class Profile(val id: String, val name: String)

/**
 * The profiles in the database: their names and order, which one you're on, and adding,
 * renaming and removing them. Everything a profile keeps is under its id (the first profile's
 * is [GistDb.DEFAULT_PROFILE]). The same rules as the iPhone's GistCore `Profiles`; Android's
 * app `Profiles` adds where each keeps its files and which profile a Context works in.
 */
object ProfileList {
    const val DEFAULT = GistDb.DEFAULT_PROFILE
    const val DEFAULT_NAME = GistDb.DEFAULT_PROFILE_NAME
    const val K_CURRENT = "currentProfile"

    /** Every profile, the first one first. */
    fun all(db: GistDb): List<Profile> = ProfileCalls.read(db, "profiles.all", JSONObject(), { allKotlin(db) }) { a ->
        JSONArray(a).let { x -> (0 until x.length()).map { x.getJSONObject(it).let { o -> Profile(o.getString("id"), o.getString("name")) } } }
    }

    private fun allKotlin(db: GistDb): List<Profile> {
        val list = db.sql.query("SELECT id, name FROM profile ORDER BY position, rowid").map { Profile(it.str("id"), it.str("name")) }
        return if (list.none { it.id == DEFAULT }) listOf(Profile(DEFAULT, DEFAULT_NAME)) + list else list
    }

    fun name(db: GistDb, id: String): String = all(db).firstOrNull { it.id == id }?.name ?: DEFAULT_NAME

    /** The profile you're looking at. */
    fun current(db: GistDb): String = ProfileCalls.read(db, "profiles.current", JSONObject(), {
        val id = GistDb.stateKotlin(db.sql, K_CURRENT)
        if (id != null && allKotlin(db).any { it.id == id }) id else DEFAULT
    }) { JSONArray("[$it]").getString(0) }

    fun setCurrent(db: GistDb, id: String) = ProfileCalls.write(db, "profiles.setCurrent", JSONObject().put("profileId", id)) { w ->
        if (allKotlin(db).any { it.id == id }) GistDb.setStateKotlin(w, K_CURRENT, id)
    }

    /** More than one profile (so it's worth saying which one something is from). */
    fun several(db: GistDb): Boolean = all(db).size > 1

    /** A new, empty profile called [name] (not the first-run examples). */
    fun add(db: GistDb, name: String, id: String = Ids.newId() + Ids.newId()): Profile {
        val p = insert(db, id, name)
        Store(db, p.id).checkins = emptyList()
        return p
    }

    /** The profile's row: last, called [name] (trimmed; "Profile" if blank). */
    internal fun insert(db: GistDb, id: String, name: String): Profile {
        val p = Profile(id, name.trim().ifEmpty { "Profile" })
        ProfileCalls.write(db, "profiles.add", JSONObject().put("profileId", id).put("name", name)) { w ->
            val position = (w.query("SELECT COALESCE(MAX(position), 0) + 1 AS p FROM profile").first().long("p"))
            w.insert("profile", mapOf("id" to p.id, "name" to p.name, "position" to position))
        }
        return p
    }

    /** Profile [id] called [name] (blank: unchanged). */
    fun rename(db: GistDb, id: String, name: String) {
        val n = name.trim().ifEmpty { return }
        ProfileCalls.write(db, "profiles.rename", JSONObject().put("profileId", id).put("name", name)) { w ->
            if (w.query("SELECT id FROM profile WHERE id = ?", id).isNotEmpty()) w.exec("UPDATE profile SET name = ? WHERE id = ?", n, id)
            else if (id == DEFAULT) w.insert("profile", mapOf("id" to DEFAULT, "name" to n, "position" to 0))
        }
    }

    /** Not the first, not the one you're on, and there. */
    fun canRemove(db: GistDb, id: String): Boolean = id != DEFAULT && id != current(db) && all(db).any { it.id == id }

    /**
     * Deletes profile [id] and everything it kept here. Its check-ins, for the phone to stop
     * their alarms, place watches and notifications; null if it can't be removed ([canRemove]).
     */
    fun remove(db: GistDb, id: String): List<Checkin>? {
        if (!canRemove(db, id)) return null
        val checkins = Store(db, id).checkins
        db.deleteProfile(id)
        return checkins
    }

    /**
     * The profile with an alarm waiting to be answered on the alarm screen: [first] if it has
     * one, else the one you're on, else any. Null when none has.
     */
    fun withAlarm(db: GistDb, first: String? = null): String? {
        val order = listOfNotNull(first, current(db)) + all(db).map { it.id }
        return order.distinct().firstOrNull { Store(db, it).alarmPending.isNotEmpty() }
    }
}

/**
 * ProfileList's and GistDb's device-wide calls through the Kotlin core, the Go core or both
 * (GoCore piece PROFILES; shared/core package profiles: "profiles.…", "state.…").
 */
internal object ProfileCalls {
    private fun usesGo() = GoCore.go != null && GoCore.useFor(GoCore.PROFILES) != GoCore.Use.KOTLIN

    private fun request(call: String, args: JSONObject) = JSONObject().put("call", call).put("args", args).toString()

    fun <T> read(db: GistDb, call: String, args: JSONObject, kotlin: () -> T, decode: (String) -> T): T {
        if (!usesGo()) return kotlin()
        return db.tx { w ->
            val req = request(call, args)
            GoCore.pick(GoCore.PROFILES, { req }, kotlin) { g -> decode(g.run(w, req)) }
        }
    }

    fun write(db: GistDb, call: String, args: JSONObject, kotlin: (SqlTx) -> Unit) = db.tx { w ->
        if (!usesGo()) return@tx kotlin(w)
        val req = request(call, args)
        GoCore.pickWrite(GoCore.PROFILES, w, { req }, { snapshot(it) }, { kotlin(w) }) { g -> g.run(w, req); Unit }
    }

    /** The profile and app_state rows, and how many rows each profile has in each table it keeps. */
    private fun snapshot(w: SqlTx): String {
        val profiles = w.queryTyped("SELECT * FROM profile ORDER BY rowid").joinToString("\n") { "profile ${it.entries()}" }
        val state = w.queryTyped("SELECT * FROM app_state ORDER BY key").joinToString("\n") { "app_state ${it.entries()}" }
        val counts = (GistDb.PROFILE_TABLES + GistDb.CHILD_TABLES).sorted().joinToString("\n") { t ->
            "$t " + w.queryTyped("SELECT profile_id, COUNT(*) AS n FROM $t GROUP BY profile_id ORDER BY profile_id").map { it.entries() }
        }
        return listOf(profiles, state, counts).joinToString("\n")
    }
}

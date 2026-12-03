package dev.gist.checkin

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
    fun all(db: GistDb): List<Profile> {
        val list = db.sql.query("SELECT id, name FROM profile ORDER BY position, rowid").map { Profile(it.str("id"), it.str("name")) }
        return if (list.none { it.id == DEFAULT }) listOf(Profile(DEFAULT, DEFAULT_NAME)) + list else list
    }

    fun name(db: GistDb, id: String): String = all(db).firstOrNull { it.id == id }?.name ?: DEFAULT_NAME

    /** The profile you're looking at. */
    fun current(db: GistDb): String {
        val id = db.state(K_CURRENT) ?: return DEFAULT
        return if (all(db).any { it.id == id }) id else DEFAULT
    }

    fun setCurrent(db: GistDb, id: String) {
        if (all(db).any { it.id == id }) db.setState(K_CURRENT, id)
    }

    /** More than one profile (so it's worth saying which one something is from). */
    fun several(db: GistDb): Boolean = all(db).size > 1

    /** A new, empty profile called [name] (not the first-run examples). */
    fun add(db: GistDb, name: String, id: String = Ids.newId() + Ids.newId()): Profile {
        val p = Profile(id, name.trim().ifEmpty { "Profile" })
        db.tx { w ->
            val position = (w.query("SELECT COALESCE(MAX(position), 0) + 1 AS p FROM profile").first().long("p"))
            w.insert("profile", mapOf("id" to p.id, "name" to p.name, "position" to position))
        }
        Store(db, p.id).checkins = emptyList()
        return p
    }

    /** Profile [id] called [name] (blank: unchanged). */
    fun rename(db: GistDb, id: String, name: String) {
        val n = name.trim().ifEmpty { return }
        db.tx { w ->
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

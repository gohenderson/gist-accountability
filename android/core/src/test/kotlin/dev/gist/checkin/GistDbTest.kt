package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The database itself: its tables, upgrades from older versions, settings, and profiles. */
class GistDbTest {
    private fun tables(sql: Sql) =
        sql.query("SELECT name FROM sqlite_master WHERE type IN ('table', 'index')").map { it.str("name") }

    private fun columns(sql: Sql, table: String) = sql.query("PRAGMA table_info($table)").map { it.str("name") }

    @Test
    fun aNewDatabaseHasEveryTableAndTheFirstProfile() {
        val sql = JdbcSql.open()
        assertTrue(tables(sql).containsAll(listOf("profile", "app_state", "setting", "checkin", "checkin_trigger", "step",
            "question", "checkin_share", "slot_result", "answer", "pending", "deleted_item", "comment", "comment_thread", "pending_effect")))
        val p = sql.query("SELECT id, name FROM profile").single()
        assertEquals(GistDb.DEFAULT_PROFILE, p.str("id"))
        assertEquals("Personal", p.str("name"))
    }

    @Test
    fun version1GetsNotes() {
        val sql = JdbcSql.open(create = false)
        // Version 1: the checkin table without is_note and note_id, and no comments.
        sql.tx { w ->
            (GistDb.SCHEMA - GistDb.COMMENTS.toSet() - GistDb.EFFECTS.toSet()).forEach { s ->
                w.exec(s.replace(Regex("\\s*is_note INTEGER NOT NULL DEFAULT 0,\\s*note_id TEXT,"), ""))
            }
        }
        assertFalse("is_note" in columns(sql, "checkin"))
        sql.tx { w ->
            w.exec("INSERT INTO profile (id, name, position) VALUES ('default', 'Personal', 0)")
            w.exec("""INSERT INTO checkin (profile_id, id, position, kind, name, enabled, about_yesterday, commitment, alert,
                snooze_minutes, voice_source, voice_headphones_only, repeat_kind, background_kind, background_interval_sec)
                VALUES ('default', 'c', 0, 'checkin', 'Daily', 1, 0, 'strict', 'sound', 10, 'text', 1, 'daily', 'none', 10)""")
            GistDb.upgrade(w, 1)
        }
        assertTrue(columns(sql, "checkin").containsAll(listOf("is_note", "note_id")))
        // What was there is a check-in, pointing to no note.
        val c = sql.query("SELECT is_note, note_id FROM checkin WHERE id = 'c'").single()
        assertEquals(0, c.int("is_note"))
        assertTrue(c.isNull("note_id"))
        assertTrue("and it gets comments", "comment" in tables(sql))
        assertTrue("and effects", "pending_effect" in tables(sql))
    }

    @Test
    fun version2GetsComments() {
        val sql = JdbcSql.open(create = false)
        sql.tx { w -> (GistDb.SCHEMA - GistDb.COMMENTS.toSet() - GistDb.EFFECTS.toSet()).forEach { w.exec(it) } }
        assertFalse("comment" in tables(sql))
        sql.tx { w -> GistDb.upgrade(w, 2) }
        assertTrue(tables(sql).containsAll(listOf("comment", "comment_thread")))
        sql.tx { w ->
            w.exec("""INSERT INTO comment (profile_id, id, thread, text, mine, created_at, updated_at, got_at)
                VALUES ('default', 'k1', 'c', 'Nice', 1, 1, 1, 1)""")
        }
        val c = sql.query("SELECT author_name, via, deleted FROM comment WHERE id = 'k1'").single()
        assertEquals("", c.str("author_name"))
        assertEquals("", c.str("via"))
        assertEquals(0, c.int("deleted"))
    }

    @Test
    fun version3GetsEffects() {
        val sql = JdbcSql.open(create = false)
        sql.tx { w -> (GistDb.SCHEMA - GistDb.EFFECTS.toSet()).forEach { w.exec(it) } }
        assertFalse("pending_effect" in tables(sql))
        sql.tx { w -> GistDb.upgrade(w, 3) }
        assertTrue("pending_effect" in tables(sql))
        sql.tx { w -> w.exec("INSERT INTO pending_effect (profile_id, kind, key, seq, created_at) VALUES ('', 'notification', 'k', 1, 1)") }
        val e = sql.query("SELECT payload, failures FROM pending_effect").single()
        assertEquals("", e.str("payload"))
        assertEquals(0, e.int("failures"))
    }

    @Test
    fun settingsKeepTheirTypes() {
        val db = GistDb(JdbcSql.open())
        db.prefs("", "test-types").edit().clear().putInt("i", 7).putLong("l", 1L shl 40).putBoolean("b", true)
            .putFloat("f", 1.5f).putString("s", "text").putStringSet("set", setOf("x", "y")).commit()
        db.clearCaches()
        val q = db.prefs("", "test-types")
        assertEquals(7, q.getInt("i", 0))
        assertEquals(1L shl 40, q.getLong("l", 0))
        assertTrue(q.getBoolean("b", false))
        assertEquals(1.5f, q.getFloat("f", 0f))
        assertEquals("text", q.getString("s", null))
        assertEquals(setOf("x", "y"), q.getStringSet("set", null))
        assertEquals(6, q.getAll().size)
        q.edit().remove("s").commit()
        db.clearCaches()
        assertFalse(db.prefs("", "test-types").contains("s"))
        // Each profile and name has its own.
        assertFalse(db.prefs("work", "test-types").contains("i"))
        assertFalse(db.prefs("", "other").contains("i"))
    }

    @Test
    fun deviceStateAndDeletingAProfile() {
        val db = GistDb(JdbcSql.open())
        assertNull(db.state("currentProfile"))
        db.setState("currentProfile", "work")
        assertEquals("work", db.state("currentProfile"))
        db.setState("currentProfile", null)
        assertNull(db.state("currentProfile"))

        db.tx { it.insert("profile", mapOf("id" to "work", "name" to "Work", "position" to 1)) }
        val work = Store(db, "work")
        val home = Store(db, "")
        work.checkins = listOf(Checkin("w", "Work thing"))
        home.checkins = listOf(Checkin("h", "Home thing"))
        work.markDone("2026-11-07", "w", "09:00")
        work.pending = listOf(Pending("w", "2026-11-07", "09:00"))
        db.prefs("work", "gist-links").edit().putString("myName", "Greg at work").commit()

        db.deleteProfile("work")
        GistDb.PROFILE_TABLES.forEach { t ->
            assertEquals(t, 0, db.sql.query("SELECT COUNT(*) AS n FROM $t WHERE profile_id = 'work'").single().int("n"))
        }
        assertTrue(db.sql.query("SELECT id FROM profile WHERE id = 'work'").isEmpty())
        assertEquals("the other profile's are kept", listOf("h"), Store(db, "").checkins.map { it.id })
    }
}

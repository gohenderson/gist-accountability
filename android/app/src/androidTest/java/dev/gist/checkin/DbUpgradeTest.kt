package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A database from an older version is brought up to date. */
@RunWith(AndroidJUnit4::class)
class DbUpgradeTest {
    @Test
    fun version1GetsNotes() {
        val db = SQLiteDatabase.create(null)
        // Version 1: the checkin table without is_note and note_id, and no comments.
        (Db.SCHEMA - Db.COMMENTS.toSet()).forEach { sql ->
            db.execSQL(sql.replace(Regex("\\s*is_note INTEGER NOT NULL DEFAULT 0,\\s*note_id TEXT,"), ""))
        }
        fun columns() = db.rawQuery("PRAGMA table_info(checkin)", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
        }
        assertTrue("is_note" !in columns())
        db.execSQL("INSERT INTO profile (id, name, position) VALUES ('default', 'Personal', 0)")
        db.execSQL("""INSERT INTO checkin (profile_id, id, position, kind, name, enabled, about_yesterday, commitment, alert,
            snooze_minutes, voice_source, voice_headphones_only, repeat_kind, background_kind, background_interval_sec)
            VALUES ('default', 'c', 0, 'checkin', 'Daily', 1, 0, 'strict', 'sound', 10, 'text', 1, 'daily', 'none', 10)""")
        Db.upgrade(db, 1)
        assertTrue(columns().containsAll(listOf("is_note", "note_id")))
        // What was there is a check-in, pointing to no note.
        db.rawQuery("SELECT is_note, note_id FROM checkin WHERE id = 'c'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
            assertTrue(c.isNull(1))
        }
        db.close()
    }

    @Test
    fun version2GetsComments() {
        val db = SQLiteDatabase.create(null)
        (Db.SCHEMA - Db.COMMENTS.toSet()).forEach { db.execSQL(it) }
        fun tables() = db.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('table', 'index')", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        assertTrue("comment" !in tables())
        Db.upgrade(db, 2)
        assertTrue(tables().containsAll(listOf("comment", "comment_thread")))
        db.execSQL("""INSERT INTO comment (profile_id, id, thread, text, mine, created_at, updated_at, got_at)
            VALUES ('default', 'k1', 'c', 'Nice', 1, 1, 1, 1)""")
        db.rawQuery("SELECT author_name, via, deleted FROM comment WHERE id = 'k1'", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("", c.getString(0))
            assertEquals("", c.getString(1))
            assertEquals(0, c.getInt(2))
        }
        db.close()
    }
}

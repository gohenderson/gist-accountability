package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Backups as data in the Go core on the phone (G2.6): the shared test file (shared/core/vectors/
 * backup.json) through the Go core on Android's SQLite, and a real backup's export, reading
 * and import in debug builds, where both cores answer and are compared.
 */
@RunWith(AndroidJUnit4::class)
class GoBackupTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        TestEnv.reset(emptyList())
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    private fun run(db: SQLiteDatabase, request: JSONObject): String {
        db.beginTransaction()
        try {
            return Gistcore.run(GoSql(AndroidSqlTx(db)), request.toString()).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    @Test fun theSharedFileThroughTheGoCore() {
        val v = JSONObject(TestEnv.instrumentation.context.assets.open("backup.json").bufferedReader().readText())
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val about = c.getString("about")
            val db = SQLiteDatabase.create(null)
            try {
                db.execSQL("PRAGMA foreign_keys = ON")
                GistDb.SCHEMA.forEach { db.execSQL(it) }
                run(db, JSONObject().put("call", "checkins.write").put("args", JSONObject().put("profile", "p").put("checkins", c.getJSONArray("checkins")).put("gone", JSONArray())))
                run(db, JSONObject().put("call", "results.put").put("args", JSONObject().put("profile", "p").put("slots", c.getJSONArray("slots"))))
                val cm = c.getJSONArray("comments")
                for (i in 0 until cm.length()) cm.getJSONObject(i).let { r ->
                    db.execSQL("INSERT INTO comment (profile_id, id, thread, text, author_name, mine, via, created_at, updated_at, deleted, got_at) VALUES ('p', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any?>(r.getString("id"), r.getString("thread"), r.getString("text"), r.getString("name"), if (r.getBoolean("mine")) 1 else 0,
                            r.getString("via"), r.getLong("at"), r.getLong("updatedAt"), if (r.getBoolean("deleted")) 1 else 0, r.getLong("gotAt")))
                }
                val answer = run(db, c.getJSONObject("request"))
                val want = c.get("answer")
                val got: Any = if (want is JSONArray) JSONArray(answer) else JSONObject(answer)
                assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(got, want, c.toString()))
            } finally {
                db.close()
            }
        }
    }

    /** Debug builds: a backup's export, reading and import, with both cores answering and no differences. */
    @Test fun aBackupMatchesInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.BACKUP))
        val store = Store(ctx)
        val task = Checkin("t1", "Call mum", task = true, enabled = false)
        val note = Checkin("n1", "Packing list", note = true, times = emptyList())
        store.checkins = listOf(Checkin("c1", "Morning", seeNote = "n1"), task, note)
        store.markDone("2026-12-01", "c1", "07:00")
        Comments(ctx).add("c1", "Nice")
        val backup = Backup(ctx)
        val text = backup.export(listOf(Backup.ExportChoice("c1", true), Backup.ExportChoice("t1", false), Backup.ExportChoice("n1", true)))
        val contents = backup.parse(text)
        assertEquals(listOf("c1", "t1", "n1"), contents.checkins.map { it.id })
        val done = backup.import(contents, listOf(
            Backup.ImportChoice("c1", Backup.Mode.COPY, true), Backup.ImportChoice("t1", Backup.Mode.UPDATE, false),
            Backup.ImportChoice("n1", Backup.Mode.COPY, false)))
        assertEquals(listOf("Morning (imported)", "Call mum", "Packing list (imported)"), done.map { it.name })
        assertEquals(done[2].id, done[0].seeNote)
        val diffs = GoCoreLog.differences(ctx)
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }
}

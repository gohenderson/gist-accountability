package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The proof of concept before G2 (CONTRACT.md, "The database adapter"): the Go core, as built
 * for Android, reads and writes through Android's SQLite inside a transaction the app opened.
 * On a database in memory, never gist.db.
 */
@RunWith(AndroidJUnit4::class)
class GoDatabaseTest {
    private fun needsGo() = assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(TestEnv.ctx))

    /**
     * A batch over two tables and pending_effect, values of every type (null, empty, a blob,
     * 2^53+1, reals, emoji, the largest long) and back, typed query arguments, a savepoint
     * undone after a constraint error and one kept, rows-changed counts; every call on the
     * caller's thread, in a few calls; and a failed command leaves nothing behind.
     */
    @Test fun theTrialPasses() {
        needsGo()
        val r = GoTrial.run()
        assertEquals(emptyList<String>(), r.problems)
        assertEquals("calls came on more than one thread", 1, r.threads)
        assertTrue("too many calls into the app: ${r.calls}", r.calls in 1..20)
        assertTrue("a failed command left its write behind", r.rolledBack)
    }

    /** Android's query binds arguments as text; the Go core's reads bind them with their types. */
    @Test fun goReadsBindTypedArguments() {
        val db = SQLiteDatabase.create(null)
        try {
            db.execSQL("CREATE TABLE t (v)")
            db.execSQL("INSERT INTO t VALUES (?)", arrayOf<Any?>(byteArrayOf(0, 1, 2)))
            db.beginTransaction()
            try {
                val tx = AndroidSqlTx(db)
                assertEquals(0L, tx.query("SELECT count(*) AS n FROM t WHERE v = ?", byteArrayOf(0, 1, 2)).first().long("n"))
                assertEquals(1L, tx.queryTyped("SELECT count(*) AS n FROM t WHERE v = ?", byteArrayOf(0, 1, 2)).first().long("n"))
                assertEquals(SqlBridge.threadId(), GoSql(tx).threadID())
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    /** Diagnostics' speed test runs every kind of call (a few runs each here). */
    @Test fun theSpeedTestRuns() {
        needsGo()
        val steps = mutableListOf<Int>()
        val lines = GoBench.run(runs = 5) { steps += it }
        assertEquals(lines.map { it.name }.toString(), GoBench.STEPS, lines.size)
        assertEquals((1..GoBench.STEPS).toList(), steps)
        lines.forEach { assertTrue(it.describe(), it.p50 >= 0 && it.p95 >= it.p50 && it.runs == 5) }
    }

    /** A slow measurement stops at the time limit once it has its minimum runs. */
    @Test fun theSpeedTestStopsAtItsTimeLimit() {
        needsGo()
        val start = android.os.SystemClock.elapsedRealtime()
        val lines = GoBench.run(runs = 1_000_000, limitMs = 100)
        assertTrue(lines.all { it.runs >= GoBench.MIN_RUNS && it.runs < 1_000_000 })
        assertTrue("took ${android.os.SystemClock.elapsedRealtime() - start} ms", android.os.SystemClock.elapsedRealtime() - start < 120_000)
    }
}

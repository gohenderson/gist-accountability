package dev.gist.checkin

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject

/**
 * The database as the Go core reaches it until G5 (CONTRACT.md, "The database adapter"):
 * gomobile's `gistcore.Sql`, implemented over a transaction the app opened ([SqlBridge]).
 * Go calls back on the thread that called into it, which is the one Android bound the
 * transaction to.
 */
class GoSql(tx: SqlTx) : gistcore.Sql {
    private val bridge = SqlBridge(tx)
    override fun query(sql: String, args: String): String = bridge.query(sql, args)
    override fun exec(sql: String, args: String): Long = bridge.exec(sql, args)
    override fun batch(stmts: String): Long = bridge.batch(stmts)
    override fun threadID(): Long = SqlBridge.threadId()
}

/**
 * The proof of concept before G2: the Go core does what G2's commands will through the app's
 * connection (a batch over two tables and pending_effect, values of every type, query
 * arguments, savepoints, a constraint error) on a database made for it in memory, never
 * gist.db. Run by the emulator tests.
 */
object GoTrial {
    class Result(val problems: List<String>, val threads: Int, val calls: Int, val rolledBack: Boolean)

    private fun database(): SQLiteDatabase = SQLiteDatabase.create(null).also { db ->
        Gistcore.trialSchema().split(";\n").forEach { db.execSQL(it) }
    }

    private fun <T> tx(db: SQLiteDatabase, block: (SqlTx) -> T): T {
        db.beginTransaction()
        try {
            return block(AndroidSqlTx(db)).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    fun run(): Result {
        val db = database()
        try {
            val report = JSONObject(tx(db) { Gistcore.databaseTrial(GoSql(it)) })
            val p = report.optJSONArray("problems") ?: JSONArray()
            // The core fails a command: the transaction the app opened leaves nothing behind.
            val failed = runCatching { tx(db) { Gistcore.databaseTrialFail(GoSql(it)) } }.isFailure
            val left = db.rawQuery("SELECT count(*) FROM trial_b WHERE name = 'should not stay'", null).use { it.moveToFirst(); it.getLong(0) }
            return Result((0 until p.length()).map { p.getString(it) }, report.getJSONArray("threads").length(),
                report.getInt("calls"), failed && left == 0L)
        } finally {
            db.close()
        }
    }
}

/**
 * Diagnostics' speed test (developer mode, any build): how long calls into the Go core take on
 * this phone, against CONTRACT.md's budgets. For 1, 50 and 300 records it times a whole call
 * (Kotlin writes the JSON, the call into Go and back, Kotlin reads the answer) and each part
 * apart, Go's own share included. Each measurement runs up to [RUNS] times, but stops after
 * [LIMIT_MS] once it has [MIN_RUNS], so the whole test takes [STEPS] × [LIMIT_MS] at most.
 */
object GoBench {
    const val RUNS = 200
    const val MIN_RUNS = 20
    const val LIMIT_MS = 1_500L
    const val STEPS = 18

    class Line(val name: String, val p50: Double, val p95: Double, val runs: Int, val budgetMs: Double?) {
        val ok: Boolean get() = budgetMs == null || p95 <= budgetMs
        fun describe() = "$name: ${ms(p50)} / ${ms(p95)} ms" + (budgetMs?.let { if (ok) " ✓" else " over ${ms(it)} ms" } ?: "") +
            if (runs < RUNS) " ($runs runs)" else ""
    }

    private fun ms(x: Double) = String.format(java.util.Locale.ROOT, if (x < 1) "%.3f" else "%.1f", x)

    private fun line(name: String, nanos: List<Long>, budgetMs: Double?): Line {
        val s = nanos.sorted()
        return Line(name, s[s.size / 2] / 1e6, s[(s.size * 95 / 100).coerceAtMost(s.size - 1)] / 1e6, s.size, budgetMs)
    }

    /** Runs [measure] (which gives one run's nanoseconds) up to [runs] times, or until [limitMs] once there are [MIN_RUNS]. */
    private fun repeat(runs: Int, limitMs: Long, measure: () -> Long): List<Long> {
        measure() // once to warm up
        val out = ArrayList<Long>(runs)
        val start = SystemClock.elapsedRealtime()
        while (out.size < runs && (out.size < minOf(MIN_RUNS, runs) || SystemClock.elapsedRealtime() - start < limitMs)) out += measure()
        return out
    }

    private fun timed(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return SystemClock.elapsedRealtimeNanos() - start
    }

    /** n check-in-like records, as JSON. */
    fun records(n: Int): String = JSONArray((0 until n).map { i ->
        JSONObject().put("id", "c%08d".format(i)).put("name", "Evening walk number $i ✓").put("enabled", true).put("task", i % 2 == 0)
            .put("times", JSONArray().put(JSONObject().put("at", "07:30").put("repeat", "daily")).put(JSONObject().put("at", "21:00").put("repeat", "mon,wed,fri")))
            .put("questions", JSONArray(listOf("How did it go?", "Anything to note?"))).put("shared", JSONArray(listOf("sidea", "sideb")))
            .put("score", i).put("note", "A short note about this one")
    }).toString()

    /** The test's lines; [progress] hears each step's number (1 to [STEPS]) as it starts. */
    fun run(runs: Int = RUNS, limitMs: Long = LIMIT_MS, progress: (Int) -> Unit = {}): List<Line> {
        val out = mutableListOf<Line>()
        var step = 0
        fun next() = progress(++step)
        next()
        out += line("Empty call", repeat(runs, limitMs) { timed { Gistcore.version() } }, 4.0)
        for ((n, budget) in listOf(1 to 4.0, 50 to 16.0, 300 to 100.0)) {
            val payload = records(n)
            val answer = Gistcore.benchEcho(payload)
            next()
            out += line("$n records, whole call", repeat(runs, limitMs) { timed { JSONObject(Gistcore.benchEcho(records(n))) } }, budget)
            next()
            out += line("  Kotlin writes", repeat(runs, limitMs) { timed { records(n) } }, null)
            next()
            out += line("  into Go and back", repeat(runs, limitMs) { timed { Gistcore.benchEcho(payload) } }, null)
            next()
            out += line("    of which in Go", repeat(runs, limitMs) { Gistcore.benchEchoNanos(payload) }, null)
            next()
            out += line("  Kotlin reads", repeat(runs, limitMs) { timed { JSONObject(answer) } }, null)
        }
        val db = SQLiteDatabase.create(null)
        try {
            db.execSQL("CREATE TABLE bench (id INTEGER PRIMARY KEY, name TEXT, at INTEGER, score REAL, data BLOB)")
            db.beginTransaction()
            try {
                for (k in 0 until 300) db.execSQL("INSERT INTO bench VALUES (?, ?, ?, ?, ?)", arrayOf<Any?>(k.toLong(), "Walk $k", 1_700_000_000_000L + k, k / 300.0, byteArrayOf(1, 2, 3)))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            db.execSQL("CREATE TABLE bench50 AS SELECT * FROM bench LIMIT 50")
            for ((table, budget) in listOf("bench50" to 16.0, "bench" to 100.0)) {
                next()
                db.beginTransaction()
                try {
                    val sql = GoSql(AndroidSqlTx(db))
                    out += line("Read ${if (table == "bench") 300 else 50} rows", repeat(runs, limitMs) { timed { Gistcore.benchQuery(sql, table) } }, budget)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        } finally {
            db.close()
        }
        return out
    }
}

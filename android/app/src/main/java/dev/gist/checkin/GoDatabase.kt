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
 * Diagnostics' speed test (debug builds): how long crossing into the Go core takes on this
 * phone, by kind of call, against CONTRACT.md's budgets. p50 and p95 of [RUNS] runs each.
 */
object GoBench {
    const val RUNS = 200

    class Line(val name: String, val p50: Double, val p95: Double, val budgetMs: Double?) {
        val ok: Boolean get() = budgetMs == null || p95 <= budgetMs
        fun describe() = "$name: ${ms(p50)} / ${ms(p95)} ms" + (budgetMs?.let { if (ok) " ✓" else " over ${ms(it)} ms" } ?: "")
    }

    private fun ms(x: Double) = String.format(java.util.Locale.ROOT, if (x < 1) "%.3f" else "%.1f", x)

    private fun percentiles(nanos: LongArray): Pair<Double, Double> {
        val s = nanos.sorted()
        return s[s.size / 2] / 1e6 to s[(s.size * 95 / 100).coerceAtMost(s.size - 1)] / 1e6
    }

    private fun time(runs: Int, block: () -> Unit): Pair<Double, Double> {
        block() // once to warm up
        val t = LongArray(runs) {
            val start = SystemClock.elapsedRealtimeNanos()
            block()
            SystemClock.elapsedRealtimeNanos() - start
        }
        return percentiles(t)
    }

    /** n check-in-like records, as JSON. */
    fun records(n: Int): String = JSONArray((0 until n).map { i ->
        JSONObject().put("id", "c%08d".format(i)).put("name", "Evening walk number $i ✓").put("enabled", true).put("task", i % 2 == 0)
            .put("times", JSONArray().put(JSONObject().put("at", "07:30").put("repeat", "daily")).put(JSONObject().put("at", "21:00").put("repeat", "mon,wed,fri")))
            .put("questions", JSONArray(listOf("How did it go?", "Anything to note?"))).put("shared", JSONArray(listOf("sidea", "sideb")))
            .put("score", i).put("note", "A short note about this one")
    }).toString()

    fun run(runs: Int = RUNS): List<Line> {
        val out = mutableListOf<Line>()
        time(runs) { Gistcore.version() }.let { (a, b) -> out += Line("Empty call", a, b, 4.0) }
        for ((n, budget) in listOf(1 to 4.0, 50 to 16.0, 300 to 100.0)) {
            val payload = records(n)
            time(runs) { JSONArray(JSONObject(Gistcore.benchEcho(records(n))).getJSONArray("data").toString()) }
                .let { (a, b) -> out += Line("$n records, both ways", a, b, budget) }
            var goNs = LongArray(runs)
            var i = 0
            time(runs) { goNs[i++ % runs] = JSONObject(Gistcore.benchEcho(payload)).getLong("goNs") }
            percentiles(goNs).let { (a, b) -> out += Line("  of which in Go", a, b, null) }
        }
        val db = SQLiteDatabase.create(null)
        try {
            db.execSQL("CREATE TABLE bench (id INTEGER PRIMARY KEY, name TEXT, at INTEGER, score REAL, data BLOB)")
            for (k in 0 until 300) db.execSQL("INSERT INTO bench VALUES (?, ?, ?, ?, ?)", arrayOf<Any?>(k.toLong(), "Walk $k", 1_700_000_000_000L + k, k / 300.0, byteArrayOf(1, 2, 3)))
            db.execSQL("CREATE TABLE bench50 AS SELECT * FROM bench LIMIT 50")
            for ((table, budget) in listOf("bench50" to 16.0, "bench" to 100.0)) {
                db.beginTransaction()
                try {
                    val sql = GoSql(AndroidSqlTx(db))
                    time(runs) { Gistcore.benchQuery(sql, table) }.let { (a, b) -> out += Line("Read ${if (table == "bench") 300 else 50} rows", a, b, budget) }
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

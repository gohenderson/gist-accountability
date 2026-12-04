package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * The app's database as the Go core reads and writes it until G5 (shared/core dbx and
 * gistcore.Sql; CONTRACT.md, "The database adapter"): coarse calls with values as JSON, inside
 * the transaction the app opened ([tx]). The app's gomobile adapter (GoSql) calls these.
 *
 * A value crosses as: null; a whole number (64 bits, exact); {"real": x}; text; {"blob":
 * base64}.
 */
class SqlBridge(private val tx: SqlTx) {
    /** Rows of [sql] with [args] (a JSON list), as JSON [{column: value}]. */
    fun query(sql: String, args: String): String =
        JSONArray(tx.queryTyped(sql, *decode(args).toTypedArray()).map { row ->
            JSONObject().apply { row.entries().forEach { (k, v) -> put(k, encode(v)) } }
        }).toString()

    /** Runs [sql] with [args]; how many rows it changed. */
    fun exec(sql: String, args: String): Long {
        tx.exec(sql, *decode(args).toTypedArray())
        return changes()
    }

    /** Runs [stmts] (JSON [{"sql", "args"}]) in order, stopping at the first error; how many rows they changed. */
    fun batch(stmts: String): Long {
        val a = JSONArray(stmts)
        var n = 0L
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            n += exec(s.getString("sql"), s.optJSONArray("args")?.toString() ?: "[]")
        }
        return n
    }

    private fun changes(): Long = tx.query("SELECT changes() AS n").first().long("n")

    companion object {
        /** This thread, for the trial's check that every call comes on the caller's thread. */
        @Suppress("DEPRECATION")
        fun threadId(): Long = Thread.currentThread().id

        fun decode(args: String): List<Any?> {
            if (args.isBlank()) return emptyList()
            val a = JSONArray(args)
            return (0 until a.length()).map { value(a.opt(it)) }
        }

        fun value(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> when {
                v.has("real") -> v.getDouble("real")
                v.has("blob") -> Base64.getDecoder().decode(v.getString("blob"))
                else -> throw IllegalArgumentException("Not a SQLite value: $v")
            }
            is Int -> v.toLong()
            is Long -> v
            is Number -> v.toDouble() // a plain number with a point
            is String -> v
            is Boolean -> if (v) 1L else 0L
            else -> throw IllegalArgumentException("Not a SQLite value: $v")
        }

        fun encode(v: Any?): Any = when (v) {
            null -> JSONObject.NULL
            is Int -> v.toLong()
            is Long -> v
            is Double -> JSONObject().put("real", v)
            is Float -> JSONObject().put("real", v.toDouble())
            is ByteArray -> JSONObject().put("blob", Base64.getEncoder().encodeToString(v))
            is Boolean -> if (v) 1L else 0L
            else -> v.toString()
        }
    }
}

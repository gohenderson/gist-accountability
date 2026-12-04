package dev.gist.checkin

/**
 * The database, as the core sees it: SQLite, with the app providing the connection (Android's
 * SQLite on the phone; a desktop SQLite in the core's tests). Just what Gist uses: queries,
 * inserts, deletes and transactions.
 */
interface Sql {
    /** Rows of [sql] (a SELECT), with [args] bound to its `?`s in order. */
    fun query(sql: String, vararg args: Any?): List<Row>

    /**
     * Runs [block] in a write transaction; nested calls join the outer one. Holds [lock] for
     * the whole transaction, always taken before SQLite's own, so two threads can't each wait
     * for the other (the caches in [GistDb] use the same lock).
     */
    fun <T> tx(block: (SqlTx) -> T): T

    /** The lock writes and the caches share. */
    val lock: Any
}

/** Writing, inside [Sql.tx]. */
interface SqlTx {
    fun query(sql: String, vararg args: Any?): List<Row>

    /**
     * Like [query], but every argument keeps its SQLite type (Long, Double, String, ByteArray or
     * null): Android's query binds them all as text. What the Go core's reads use ([SqlBridge]).
     */
    fun queryTyped(sql: String, vararg args: Any?): List<Row> = query(sql, *args)

    /** A statement that returns no rows (CREATE, ALTER, UPDATE...). */
    fun exec(sql: String, vararg args: Any?)

    /** Inserts a row of [values] (column → value; null is NULL). [replace]: replaces a row with the same key. */
    fun insert(table: String, values: Map<String, Any?>, replace: Boolean = false)

    /** Deletes the rows of [table] matching [where] (with `?`s for [args]); how many. */
    fun delete(table: String, where: String, vararg args: Any?): Int
}

/** One row: column → value (Long, Double, String, ByteArray or null, as SQLite keeps them). */
class Row(private val values: Map<String, Any?>) {
    private fun v(col: String): Any? {
        require(col in values) { "No column $col" }
        return values[col]
    }

    fun isNull(col: String): Boolean = v(col) == null
    fun str(col: String): String = v(col).toString()
    fun strOrNull(col: String): String? = v(col)?.toString()
    fun long(col: String): Long = (v(col) as Number).toLong()
    fun longOrNull(col: String): Long? = (v(col) as Number?)?.toLong()
    fun int(col: String): Int = long(col).toInt()
    fun intOrNull(col: String): Int? = longOrNull(col)?.toInt()
    fun dbl(col: String): Double = (v(col) as Number).toDouble()
    fun bool(col: String): Boolean = long(col) != 0L

    /** Every column and its value. */
    fun entries(): Map<String, Any?> = values

    override fun toString() = values.toString()
}

/** Booleans as SQLite keeps them. */
internal fun bit(b: Boolean): Int = if (b) 1 else 0

/** Now, in epoch ms: the system clock, or one the tests set. */
fun interface Clock {
    fun now(): Long

    companion object {
        val SYSTEM = Clock { System.currentTimeMillis() }
    }
}

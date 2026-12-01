package dev.gist.checkin

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

/**
 * [Sql] on a desktop SQLite (sqlite-jdbc), for the core's tests: an in-memory database with
 * Gist's tables, set up as the phone's is (foreign keys on).
 */
class JdbcSql private constructor(private val conn: Connection) : Sql {
    override val lock = Any()
    private var depth = 0

    override fun query(sql: String, vararg args: Any?): List<Row> = select(conn, sql, args)

    override fun <T> tx(block: (SqlTx) -> T): T = synchronized(lock) {
        if (depth > 0) return block(Tx())
        conn.autoCommit = false
        depth++
        try {
            val r = block(Tx())
            conn.commit()
            r
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        } finally {
            depth--
            conn.autoCommit = true
        }
    }

    inner class Tx : SqlTx {
        override fun query(sql: String, vararg args: Any?): List<Row> = select(conn, sql, args)

        override fun exec(sql: String, vararg args: Any?) {
            conn.prepareStatement(sql).use { st -> bind(st, args); st.execute() }
        }

        override fun insert(table: String, values: Map<String, Any?>, replace: Boolean) {
            val cols = values.keys.toList()
            val sql = "INSERT ${if (replace) "OR REPLACE " else ""}INTO $table (${cols.joinToString()}) VALUES (${cols.joinToString { "?" }})"
            conn.prepareStatement(sql).use { st -> bind(st, cols.map { values[it] }.toTypedArray()); st.executeUpdate() }
        }

        override fun delete(table: String, where: String, vararg args: Any?): Int =
            conn.prepareStatement("DELETE FROM $table WHERE $where").use { st -> bind(st, args); st.executeUpdate() }
    }

    companion object {
        /** A new, empty in-memory database, with Gist's tables (or none: [create] false). */
        fun open(create: Boolean = true): JdbcSql {
            val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
            conn.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
            return JdbcSql(conn).also { sql -> if (create) sql.tx { GistDb.create(it) } }
        }

        private fun bind(st: PreparedStatement, args: Array<out Any?>) {
            args.forEachIndexed { i, a -> st.setObject(i + 1, if (a is Boolean) (if (a) 1 else 0) else a) }
        }

        private fun select(conn: Connection, sql: String, args: Array<out Any?>): List<Row> =
            conn.prepareStatement(sql).use { st ->
                bind(st, args)
                st.executeQuery().use { rs ->
                    val md = rs.metaData
                    val out = ArrayList<Row>()
                    while (rs.next()) {
                        val m = HashMap<String, Any?>()
                        for (i in 1..md.columnCount) m[md.getColumnLabel(i)] = rs.getObject(i)
                        out.add(Row(m))
                    }
                    out
                }
            }
    }
}

/** A clock the tests move by hand. */
class TestClock(var ms: Long = 1_760_000_000_000) : Clock {
    override fun now() = ms
    fun advance(by: Long) {
        ms += by
    }
}

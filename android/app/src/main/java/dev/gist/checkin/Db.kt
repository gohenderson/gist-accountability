package dev.gist.checkin

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Gist's database file on the phone (gist.db), opened with Android's SQLite. What's in it, and
 * the code that reads and writes check-ins, results and settings, is in the core ([GistDb],
 * [Store]); this opens the file, creates or upgrades it, and gives the core an [Sql] over it
 * ([core]). Code not yet in the core uses [tx] and [read] directly.
 *
 * The first time it opens on a phone that had Gist before, it takes everything from the old
 * preferences files ([LegacyImport]) in the same transaction, then deletes those files.
 */
class Db private constructor(private val context: Context) :
    SQLiteOpenHelper(context, NAME, null, VERSION) {

    /** Imported from the old preferences files in onCreate: those files can go once it's committed. */
    @Volatile
    private var imported = false

    /** The core's view of this database (and its caches). */
    val core = GistDb(AndroidSql(this))

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        GistDb.create(AndroidSqlTx(db))
        imported = LegacyImport.run(context, db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = GistDb.upgrade(AndroidSqlTx(db), oldVersion)

    /**
     * Runs [block] in a transaction; nested calls join the outer one. Writes hold this object's
     * lock (the one the caches use) for the whole transaction, always taken before SQLite's,
     * so two threads can't each wait for the other.
     */
    fun <T> tx(block: (SQLiteDatabase) -> T): T = synchronized(this) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = block(db)
            db.setTransactionSuccessful()
            r
        } finally {
            db.endTransaction()
        }
    }

    val read: SQLiteDatabase get() = readableDatabase

    fun clearCaches() = core.clearCaches()

    /**
     * Imports old preferences files now (they're normally only there on the first open after
     * updating from a version before the database; tests write some to check the import).
     */
    fun importLegacyNow() {
        val ok = tx { LegacyImport.run(context, it) }
        clearCaches()
        if (ok) LegacyImport.deleteOldFiles(context)
    }

    /** A device-wide value (which profile you're on, access to the Gist folder). */
    fun state(key: String): String? = core.state(key)

    fun setState(key: String, value: String?) = core.setState(key, value)

    /** Deletes everything profile [id] keeps here. */
    fun deleteProfile(id: String) = core.deleteProfile(id)

    companion object {
        const val NAME = GistDb.NAME
        const val VERSION = GistDb.VERSION

        @Volatile
        private var instance: Db? = null

        fun get(context: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(context.applicationContext).also { db ->
                db.writableDatabase // creates (and imports) now, not halfway through something else
                if (db.imported) LegacyImport.deleteOldFiles(context.applicationContext)
                instance = db
            }
        }
    }
}

/** One profile's check-ins, results and settings: [Store] for the profile [context] works in. */
fun Store(context: Context): Store = Store(Db.get(context).core, Profiles.of(context))

/** The core's [Sql] on Android's SQLite, sharing [Db]'s lock and transactions. */
private class AndroidSql(private val db: Db) : Sql {
    override val lock: Any get() = db
    override fun query(sql: String, vararg args: Any?): List<Row> = db.read.select(sql, args)
    override fun <T> tx(block: (SqlTx) -> T): T = db.tx { block(AndroidSqlTx(it)) }
}

/** Writing to Android's SQLite, inside a transaction (or creating and upgrading the file). */
class AndroidSqlTx(private val w: SQLiteDatabase) : SqlTx {
    override fun query(sql: String, vararg args: Any?): List<Row> = w.select(sql, args)

    /** Binds each argument with its own type (rawQuery would bind them all as text). */
    override fun queryTyped(sql: String, vararg args: Any?): List<Row> =
        w.rawQueryWithFactory({ _, driver, editTable, query ->
            args.forEachIndexed { i, a ->
                when (val v = bindable(a)) {
                    null -> query.bindNull(i + 1)
                    is Long -> query.bindLong(i + 1, v)
                    is Int -> query.bindLong(i + 1, v.toLong())
                    is Double -> query.bindDouble(i + 1, v)
                    is Float -> query.bindDouble(i + 1, v.toDouble())
                    is ByteArray -> query.bindBlob(i + 1, v)
                    else -> query.bindString(i + 1, v.toString())
                }
            }
            android.database.sqlite.SQLiteCursor(driver, editTable, query)
        }, sql, null, null).use { rows(it) }

    override fun exec(sql: String, vararg args: Any?) {
        if (args.isEmpty()) w.execSQL(sql) else w.execSQL(sql, args.map { bindable(it) }.toTypedArray())
    }

    override fun insert(table: String, values: Map<String, Any?>, replace: Boolean) {
        val cv = ContentValues()
        values.forEach { (k, v) ->
            when (v) {
                null -> cv.putNull(k)
                is String -> cv.put(k, v)
                is Int -> cv.put(k, v)
                is Long -> cv.put(k, v)
                is Double -> cv.put(k, v)
                is Float -> cv.put(k, v)
                is Boolean -> cv.put(k, if (v) 1 else 0)
                is ByteArray -> cv.put(k, v)
                else -> cv.put(k, v.toString())
            }
        }
        if (replace) w.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        else w.insertOrThrow(table, null, cv)
    }

    override fun delete(table: String, where: String, vararg args: Any?): Int =
        w.delete(table, where, args.map { it?.toString() }.toTypedArray())
}

private fun bindable(v: Any?): Any? = if (v is Boolean) (if (v) 1L else 0L) else v

/** Rows of [sql], as the core reads them. */
private fun SQLiteDatabase.select(sql: String, args: Array<out Any?>): List<Row> =
    rawQuery(sql, args.map { it?.let { a -> bindable(a).toString() } }.toTypedArray()).use { rows(it) }

/** A cursor's rows, as the core reads them. */
private fun rows(c: Cursor): List<Row> = run {
        val out = ArrayList<Row>(c.count)
        while (c.moveToNext()) {
            val m = HashMap<String, Any?>(c.columnCount)
            for (i in 0 until c.columnCount) {
                m[c.getColumnName(i)] = when (c.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                    Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                    else -> c.getString(i)
                }
            }
            out.add(Row(m))
        }
        out
    }

// ---------------------------------------------------------------- cursor helpers

internal fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col))
internal fun Cursor.strOrNull(col: String): String? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getString(it) }
internal fun Cursor.int(col: String): Int = getInt(getColumnIndexOrThrow(col))
internal fun Cursor.intOrNull(col: String): Int? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getInt(it) }
internal fun Cursor.long(col: String): Long = getLong(getColumnIndexOrThrow(col))
internal fun Cursor.longOrNull(col: String): Long? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getLong(it) }
internal fun Cursor.dbl(col: String): Double = getDouble(getColumnIndexOrThrow(col))
internal fun Cursor.bool(col: String): Boolean = getInt(getColumnIndexOrThrow(col)) != 0

internal inline fun <T> Cursor.rows(block: (Cursor) -> T): List<T> = use { c ->
    val out = ArrayList<T>(c.count)
    while (c.moveToNext()) out.add(block(c))
    out
}

internal fun ContentValues.putBool(key: String, v: Boolean) = put(key, if (v) 1 else 0)

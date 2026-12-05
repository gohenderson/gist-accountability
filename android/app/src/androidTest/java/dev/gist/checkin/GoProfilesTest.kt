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
 * Profiles and device-wide values in the Go core on the phone (G2.5): the shared test file
 * (shared/core/vectors/profiles.json) through the Go core on Android's SQLite, and Gist's own
 * profile calls in debug builds, where both cores write and their rows are compared.
 */
@RunWith(AndroidJUnit4::class)
class GoProfilesTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        TestEnv.reset(emptyList())
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    @Test fun theSharedFileThroughTheGoCore() {
        val v = JSONObject(TestEnv.instrumentation.context.assets.open("profiles.json").bufferedReader().readText())
        val cases = v.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(cases.size >= 15)
        for (c in cases) {
            val about = c.getString("about")
            val db = SQLiteDatabase.create(null)
            try {
                db.execSQL("PRAGMA foreign_keys = ON")
                GistDb.SCHEMA.forEach { db.execSQL(it) }
                val tables = c.getJSONObject("tables")
                (listOf("profile", "app_state", "checkin", "step", "slot_result") + tables.keys().asSequence().sorted()).distinct().forEach { t ->
                    val rows = tables.optJSONArray(t) ?: return@forEach
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        val keys = r.keys().asSequence().toList()
                        db.execSQL("INSERT INTO $t (${keys.joinToString()}) VALUES (${keys.joinToString { "?" }})", keys.map { r.get(it) }.toTypedArray())
                    }
                }
                var answer: String? = null
                db.beginTransaction()
                try {
                    answer = Gistcore.run(GoSql(AndroidSqlTx(db)), c.getJSONObject("request").toString())
                    db.setTransactionSuccessful()
                } catch (e: Exception) {
                    assertTrue("$about: ${e.message}", c.optString("error").isNotEmpty() && e.message!!.startsWith(c.getString("error")))
                } finally {
                    db.endTransaction()
                }
                if (c.optString("error").isEmpty()) {
                    val want = c.get("answer")
                    val got: Any = when (want) {
                        is JSONObject -> JSONObject(answer!!)
                        is JSONArray -> JSONArray(answer!!)
                        else -> JSONArray("[$answer]").get(0)
                    }
                    assertTrue("$about: answer\n $answer\n file $want", JsonTrees.same(got, want, c.toString()))
                }
                val tx = AndroidSqlTx(db)
                fun rows(sql: String) = JSONArray().apply {
                    tx.queryTyped(sql).forEach { r -> put(JSONObject().apply { r.entries().forEach { (k, x) -> put(k, x ?: JSONObject.NULL) } }) }
                }
                val counts = JSONObject()
                (GistDb.PROFILE_TABLES + GistDb.CHILD_TABLES).forEach { t ->
                    counts.put(t, JSONObject().apply {
                        tx.queryTyped("SELECT profile_id, COUNT(*) AS n FROM $t GROUP BY profile_id").forEach { put(it.str("profile_id"), it.long("n")) }
                    })
                }
                assertTrue("$about: profiles", JsonTrees.same(rows("SELECT * FROM profile ORDER BY rowid"), c.get("profileAfter"), c.toString()))
                assertTrue("$about: app_state", JsonTrees.same(rows("SELECT * FROM app_state ORDER BY key"), c.get("appStateAfter"), c.toString()))
                assertTrue("$about: counts $counts", JsonTrees.same(counts, c.get("countsAfter"), c.toString()))
            } finally {
                db.close()
            }
        }
    }

    /** Debug builds: Gist's own profile calls run in both cores, with no differences. */
    @Test fun gistsProfilesMatchInBothCores() {
        assertEquals(GoCore.Use.BOTH, GoCore.useFor(GoCore.PROFILES))
        val core = Db.get(ctx).core
        val before = ProfileList.current(core)
        val p = ProfileList.add(core, "  Go test  ")
        assertEquals("Go test", p.name)
        ProfileList.rename(core, p.id, "Go test 2")
        assertEquals("Go test 2", ProfileList.name(core, p.id))
        ProfileList.setCurrent(core, p.id)
        assertEquals(p.id, ProfileList.current(core))
        ProfileList.setCurrent(core, before)
        core.setState("go-test", "x")
        assertEquals("x", core.state("go-test"))
        core.setState("go-test", null)
        assertEquals(null, core.state("go-test"))
        assertTrue(ProfileList.remove(core, p.id) != null)
        assertTrue(ProfileList.all(core).none { it.id == p.id })
        val diffs = GoCoreLog.differences(ctx)
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }
}

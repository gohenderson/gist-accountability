package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Gist's database tables are the iPhone app's too: both match shared/db/schema.sql. */
class SchemaTest {
    /** SQL with its comments gone and its spacing made the same: statement by statement. */
    private fun statements(sql: String): List<String> =
        sql.lines().filterNot { it.trim().startsWith("--") }.joinToString(" ").split(";")
            .map { it.trim().split(Regex("\\s+")).joinToString(" ").replace("( ", "(").replace(" )", ")") }
            .filter { it.isNotEmpty() }

    @Test
    fun theSchemaIsShared() {
        val shared = File("../../shared/db/schema.sql").readText()
        assertEquals(statements(shared), statements(GistDb.SCHEMA.joinToString(";\n")))
    }
}

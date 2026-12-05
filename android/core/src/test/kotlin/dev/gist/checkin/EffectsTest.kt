package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Effects waiting to be carried out (pending_effect): coalescing, seq, done, failures. */
class EffectsTest {
    private val db = GistDb(JdbcSql.open())
    private val host = FakeHost()

    private fun comment(id: String, thread: String, mine: Boolean = false) = db.tx { w ->
        w.insert("comment", mapOf("profile_id" to "", "id" to id, "thread" to thread, "text" to "Text $id", "author_name" to "Jess",
            "mine" to bit(mine), "via" to "L1", "created_at" to 1L, "updated_at" to 1L, "deleted" to 0, "got_at" to 1L))
    }

    @Test fun writingAgainReplacesAndRaisesSeq() {
        db.tx { w -> Effects.put(w, "", "notification", "k", "a", 10) }
        db.tx { w -> Effects.put(w, "", "notification", "k", "b", 20) }
        val e = Effects.pending(db, "").single()
        assertEquals(2L, e.seq)
        assertEquals("b", e.payload)
        assertEquals(10L, e.createdAt)
    }

    @Test fun commentNotificationsGatherAndAreShownOnce() {
        comment("a", "t")
        comment("b", "t")
        comment("m", "t", mine = true)
        db.tx { w -> Effects.notifyComments(w, "", "t", listOf("a"), 1) }
        db.tx { w -> Effects.notifyComments(w, "", "t", listOf("b", "a", "m", "gone"), 2) }
        assertEquals(listOf("a", "b", "m", "gone"), JSONObject(Effects.pending(db, "").single().payload).getJSONArray("ids").let { a ->
            (0 until a.length()).map { a.getString(it) }
        })
        assertEquals(1, Effects.run(db, "", host))
        assertEquals(listOf("a", "b"), host.shown.map { it.id })
        assertTrue(Effects.pending(db, "").isEmpty())
        assertEquals(0, Effects.run(db, "", host))
    }

    @Test fun anEffectWrittenAgainWhileItWasCarriedOutStays() {
        db.tx { w -> Effects.put(w, "", "notification", "comments:t", """{"v":1,"thread":"t","ids":[]}""", 1) }
        val e = Effects.pending(db, "").single()
        db.tx { w -> Effects.put(w, "", "notification", "comments:t", """{"v":1,"thread":"t","ids":["x"]}""", 2) }
        Effects.done(db, e)
        assertEquals(2L, Effects.pending(db, "").single().seq)
    }

    @Test fun oneThatFailsOrIsUnknownStaysWithItsFailuresCounted() {
        db.tx { w -> Effects.put(w, "", "notification", "comments:t", "not json", 1) }
        db.tx { w -> Effects.put(w, "", "teleport", "x", "", 1) }
        assertEquals(0, Effects.run(db, "", host))
        assertEquals(listOf(1, 1), Effects.pending(db, "").map { it.failures })
        Effects.run(db, "", host)
        assertEquals(listOf(2, 2), Effects.all(db).map { it.failures })
    }

    @Test fun eachProfileHasItsOwn() {
        db.tx { w -> Effects.put(w, "work", "notification", "k", "", 1) }
        assertTrue(Effects.pending(db, "").isEmpty())
        assertEquals(1, Effects.pending(db, "work").size)
        db.deleteProfile("work")
        assertTrue(Effects.all(db).isEmpty())
    }
}

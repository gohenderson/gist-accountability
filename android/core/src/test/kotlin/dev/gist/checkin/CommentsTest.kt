package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Comments on a desktop SQLite: writing, editing and deleting yours; your devices; what goes to
 * a connection and what's taken from one (each side changes only its own); and backups. The
 * emulator's CommentsTest goes through a real connection folder and the screens.
 */
class CommentsTest {
    private val clock = TestClock(10_000)
    private val db = GistDb(JdbcSql.open())
    private val store = Store(db, "", clock)
    private var name = "Alex"
    private val comments = Comments(db, "", { name }, clock)

    private fun checkin(id: String, sharedWith: Set<String> = emptySet()) = Checkin(id, id, sharedWith = sharedWith)

    @Test
    fun yoursCanBeWrittenEditedAndDeleted() {
        store.checkins = listOf(checkin("c"))
        val c = comments.add("c", "  Good start  ", now = 1_000)!!
        assertEquals("Good start", c.text)
        assertEquals("Alex", c.authorName)
        assertTrue(c.mine)
        assertNull("not an empty one", comments.add("c", "   "))
        assertEquals(listOf("Good start"), comments.on("c").map { it.text })
        assertEquals("yours aren't new to you", 0, comments.unread("c"))
        assertFalse("unchanged", comments.edit(c.id, "Good start", now = 2_000))
        assertTrue(comments.edit(c.id, "Great start", now = 2_000))
        assertEquals("Great start", comments.get(c.id)!!.text)
        assertEquals(2_000L, comments.get(c.id)!!.updatedAt)
        assertTrue(comments.delete(c.id, now = 3_000))
        assertFalse("already deleted", comments.delete(c.id, now = 4_000))
        assertTrue(comments.on("c").isEmpty())
        assertTrue("kept as a tombstone, so the delete spreads", comments.get(c.id)!!.deleted)
        assertEquals("", comments.get(c.id)!!.text)
        // Deleting the check-in takes its comments with it.
        comments.add("c", "Again")
        store.checkins = emptyList()
        assertTrue(comments.all().none { it.thread == "c" })
    }

    @Test
    fun threads() {
        assertEquals("c", comments.threadOf(checkin("c")))
        assertEquals("the copy you added has its connection's thread", "L1/t", comments.threadOf(checkin("c").copy(linkedFrom = "L1/t")))
        assertEquals("L1/t", comments.threadOf("L1", checkin("t")))
    }

    @Test
    fun yourDevicesTakeTheLaterChange() {
        store.checkins = listOf(checkin("c"))
        val mine = Comment("k1", "c", "From my tablet", "Alex", mine = true, at = 1_000)
        val hers = Comment("k2", "c", "From Jess", "Jess", mine = false, via = "l1", at = 1_100)
        val items = mapOf("k:k1" to Comments.toJson(mine).toString(), "k:k2" to Comments.toJson(hers).toString())
        val news = comments.takeDeviceItems(items, now = 5_000)!!
        assertEquals("only someone else's is news", listOf("k2"), news.map { it.id })
        assertEquals(listOf("From my tablet", "From Jess"), comments.on("c").map { it.text })
        assertTrue(comments.get("k1")!!.mine)
        assertEquals(1, comments.unread("c"))
        comments.markSeen("c", now = 6_000)
        assertEquals(0, comments.unread("c"))
        // An older copy changes nothing; a newer one wins.
        assertNull(comments.takeDeviceItems(items))
        val edited = mine.copy(text = "Edited on my tablet", updatedAt = 2_000)
        assertNotNull(comments.takeDeviceItems(mapOf("k:k1" to Comments.toJson(edited).toString())))
        assertEquals("Edited on my tablet", comments.get("k1")!!.text)
        // Every comment goes out to your devices.
        assertEquals(setOf("k:k1", "k:k2"), comments.deviceItems().keys)
        // On something of yours that's been deleted: not brought back.
        store.tracking = true
        store.checkins = listOf(checkin("c"), checkin("gone"))
        store.checkins = listOf(checkin("c"))
        assertNull(comments.takeDeviceItems(mapOf("k:k9" to Comments.toJson(mine.copy(id = "k9", thread = "gone")).toString())))
    }

    /** shared/sync/files/comments.json: comments as each app sends them (the iPhone app's CommentsTests reads it too). */
    @Test
    fun theSharedSamples() {
        val v = JSONObject(File("../../shared/sync/files/comments.json").readText())
        fun items(k: String): Map<String, String> = v.getJSONObject(k).let { o -> o.keys().asSequence().associateWith { o.getJSONObject(it).toString() } }
        val mine = v.getJSONArray("mine").let { a ->
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                checkin(o.getString("id"), o.getJSONArray("sharedWith").let { s -> (0 until s.length()).map { s.getString(it) }.toSet() })
            }
        }
        assertNotNull(comments.takeLinkItems(v.getString("linkId"), items("link"), mine))
        val expect = v.getJSONObject("expect")
        expect.keys().forEach { thread ->
            val texts = expect.getJSONArray(thread).let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(thread, texts, comments.on(thread).map { it.text })
        }
        assertTrue(comments.get("j3")!!.deleted)
        // From your other device: yours stays yours; one already here from the connection is only updated if newer.
        assertNotNull(comments.takeDeviceItems(items("device")))
        assertTrue(comments.get("k1")!!.mine)
        assertEquals(listOf("From my tablet", "Nice walk"), comments.on("walk").map { it.text })
    }

    private fun jess(on: String, item: String, text: String, at: Long = 1_000, updatedAt: Long = at, deleted: Boolean = false) =
        JSONObject().put("on", on).put("item", item).put("name", "Jess").put("text", text).put("at", at).put("updatedAt", updatedAt)
            .apply { if (deleted) put("deleted", true) }.toString()

    @Test
    fun onSomethingTheyShareYouSendOnlyYoursAndNobodyChangesAnothersComment() {
        val thread = "L1/t"
        assertNotNull(comments.takeLinkItems("L1", mapOf("~c:j1" to jess("t", "sender", "Call before 5")), emptyList()))
        val got = comments.on(thread).single()
        assertEquals("Call before 5", got.text)
        assertEquals("Jess", got.authorName)
        assertEquals("L1", got.via)
        assertEquals(1, comments.unread(thread))

        // Yours goes to her, on her item; hers isn't sent back.
        val mine = comments.add(thread, "Will do")!!
        name = "Alex H"
        val out = comments.linkItems("L1", emptyList())
        assertEquals(setOf("~c:${mine.id}"), out.keys)
        val sent = JSONObject(out.getValue("~c:${mine.id}"))
        assertEquals("t", sent.getString("on"))
        assertEquals("you", sent.getString("item"))
        assertEquals("your name as it is now", "Alex H", sent.getString("name"))
        assertTrue("not to another connection", comments.linkItems("L2", emptyList()).isEmpty())

        // She edits hers; she can't change yours, and another connection can't change hers.
        comments.takeLinkItems("L1", mapOf(
            "~c:j1" to jess("t", "sender", "Call before 6", updatedAt = 2_000),
            "~c:${mine.id}" to jess("t", "sender", "Changed by Jess", updatedAt = Long.MAX_VALUE / 2),
        ), emptyList())
        assertEquals("Call before 6", comments.get("j1")!!.text)
        assertEquals("Will do", comments.get(mine.id)!!.text)
        assertNull(comments.takeLinkItems("L2", mapOf("~c:j1" to jess("t", "sender", "Hijacked", updatedAt = 9_000)), emptyList()))
        assertEquals("Call before 6", comments.get("j1")!!.text)
        // An older copy changes nothing; she deletes hers.
        assertNull(comments.takeLinkItems("L1", mapOf("~c:j1" to jess("t", "sender", "Old", updatedAt = 1_500)), emptyList()))
        comments.takeLinkItems("L1", mapOf("~c:j1" to jess("t", "sender", "", updatedAt = 3_000, deleted = true)), emptyList())
        assertEquals(listOf("Will do"), comments.on(thread).map { it.text })
    }

    @Test
    fun onYoursEveryoneItsSharedWithSeesTheSameThread() {
        val mine = listOf(checkin("c", setOf("L1")), checkin("p"), checkin("their-copy", setOf("L1")).copy(linkedFrom = "L1/x"))
        store.checkins = mine
        // Her comment on yours is taken; one on something you don't share with her isn't.
        comments.takeLinkItems("L1", mapOf(
            "~c:j1" to jess("c", "you", "Nice walk"),
            "~c:j2" to jess("p", "you", "Peeking"),
        ), mine)
        assertEquals(listOf("Nice walk"), comments.on("c").map { it.text })
        assertTrue(comments.on("p").isEmpty())
        assertNull(comments.get("j2"))
        // Yours, and hers, go out on your item (so everyone it's shared with sees them all).
        val reply = comments.add("c", "Thanks")!!
        comments.add("p", "Just for me")
        val reads = comments.linkItems("L1", mine)
        assertEquals("sender", JSONObject(reads.getValue("~c:${reply.id}")).getString("item"))
        assertEquals("c", JSONObject(reads.getValue("~c:${reply.id}")).getString("on"))
        assertEquals("Jess", JSONObject(reads.getValue("~c:j1")).getString("name"))
        assertEquals("only what's shared with her", 2, reads.keys.count { it.startsWith("~c:") })
        // Another connection it's shared with gets the whole thread, hers included.
        val both = mine.map { if (it.id == "c") it.copy(sharedWith = setOf("L1", "L2")) else it }
        assertEquals(2, comments.linkItems("L2", both).size)
        // Deleted ones go out as deleted.
        comments.delete(reply.id)
        assertTrue(JSONObject(comments.linkItems("L1", mine).getValue("~c:${reply.id}")).getBoolean("deleted"))
    }

    @Test
    fun backupsKeepTheThreadAndACopyGetsNewIds() {
        store.checkins = listOf(checkin("c"))
        val a = comments.add("c", "First", now = 1_000)!!
        comments.takeDeviceItems(mapOf("k:j" to Comments.toJson(Comment("j", "c", "Hers", "Jess", mine = false, via = "L1", at = 1_100)).toString()))
        val saved: JSONArray = comments.backup("c")
        assertEquals(2, saved.length())
        assertEquals("Alex", saved.getJSONObject(0).getString("name"))

        // Restored onto the same thread: nothing new, and nothing older overwrites.
        assertEquals(0, comments.restore("c", saved, keepIds = true))
        comments.edit(a.id, "Edited", now = 2_000)
        assertEquals(0, comments.restore("c", saved, keepIds = true))
        assertEquals("Edited", comments.get(a.id)!!.text)

        // A copy, on another thread: the same comments under new ids, not counted as new.
        assertEquals(2, comments.restore("copy", saved, keepIds = false))
        assertEquals(listOf("First", "Hers"), comments.on("copy").map { it.text })
        assertTrue(comments.on("copy").none { it.id == a.id || it.id == "j" })
        assertEquals(0, comments.unread("copy"))

        // From an empty database (a restore on a new phone): kept under their ids.
        val fresh = Comments(GistDb(JdbcSql.open()), "", { "Alex" }, clock)
        assertEquals(2, fresh.restore("c", saved, keepIds = true))
        assertEquals(setOf(a.id, "j"), fresh.on("c").map { it.id }.toSet())
    }

    @Test
    fun eachProfileHasItsOwn() {
        comments.add("c", "Personal")
        val work = Comments(db, "work", { "Alex at work" }, clock)
        assertTrue(work.on("c").isEmpty())
        work.add("c", "Work")
        assertEquals(listOf("Personal"), comments.on("c").map { it.text })
    }
}

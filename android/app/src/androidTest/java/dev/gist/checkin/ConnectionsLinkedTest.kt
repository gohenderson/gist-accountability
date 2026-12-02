package dev.gist.checkin

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.not
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Connections, step 2, on the pages: adding what's shared with you from the start page, and
 * who can do a shared task. The test plays Jess, the other copy, through the protocol; the
 * logic is tested on the JVM (core's ConnectionsLinkedTest).
 */
@RunWith(AndroidJUnit4::class)
class ConnectionsLinkedTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val links get() = Connections(TestEnv.ctx) { FileFolder(File(it)) }
    private val store get() = Store(TestEnv.ctx)

    /** Jess's side of the connection: her id, keys and what she's published. */
    private lateinit var link: Link
    private lateinit var key: ByteArray
    private val jess = "jess"
    private var jessSeq = 0
    private var jessSent = mapOf<String, String>()

    @Before
    fun setUp() {
        Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()
        dir = File(TestEnv.ctx.cacheDir, "link-${System.nanoTime()}").apply { mkdirs() }
        links.myName = "Alex"
    }

    @After
    fun tearDown() {
        Profiles.prefs(TestEnv.ctx, "gist-links").edit().clear().commit()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    /** You invite, Jess joins. */
    private fun connect(mine: List<Checkin> = emptyList()) {
        TestEnv.reset(mine)
        link = links.invite(dir.path)
        val (pub, priv) = LinkCrypto.newKeyPair()
        val inv = links.invitation(link)!!.first
        val now = System.currentTimeMillis()
        LinkProtocol.writeHello(FileFolder(dir), LinkHello(jess, "Jess", pub, LinkInvites.proof(inv.token, link.id, jess, pub, now), now))
        key = LinkCrypto.sharedKey(priv, link.publicKey, link.id)
        links.sync()
        link = links.all.single()
    }

    /** Jess publishes [items] (her whole share now). */
    private fun jessShares(vararg items: Checkin, done: Map<String, Long> = emptyMap()) {
        val now = items.associate { it.id to store.checkinToJson(it).toString() }.toMutableMap()
        if (done.isNotEmpty()) now[Connections.DONE_KEY] = JSONObject(done as Map<*, *>).toString()
        val (set, removed) = LinkProtocol.diff(jessSent, now)
        jessSeq++
        LinkProtocol.publish(FileFolder(dir), link.id, jess, key, jessSeq, set, removed, now)
        jessSent = now
        links.sync()
    }

    private fun herTask(id: String, name: String, who: String = Store.LINK_ANYONE) =
        Library.task(id).copy(name = name, description = "Notes for $name", enabled = true, linkedAssignee = who)

    @Test
    fun theStartPageOffersToAddAndShowsWhoItsFrom() {
        connect(listOf(TestEnv.checkin("c", "Daily")))
        jessShares(herTask("t", "Call the plumber"), herTask("o", "Her own thing", Store.LINK_OWNER))
        TestEnv.store.startTab = Store.TAB_TASKS
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("assigned:${link.id}:t")).perform(scrollTo()).check(matches(withText("anyone can do it")))
            onView(tagged("assigned:${link.id}:o")).perform(scrollTo()).check(matches(withText("only Jess can do it")))
            onView(tagged("add-shared:${link.id}:o")).check(doesNotExist())
            onView(tagged("add-shared:${link.id}:t")).perform(scrollTo(), click())
            // Now it's on your list (and not under From Jess).
            TestEnv.eventually { onView(tagged("shared:${link.id}:t")).check(doesNotExist()) }
        }
        val mine = links.added(link).getValue("t")
        TestEnv.store.expandedCheckin = mine.id
        ActivityScenario.launch<MainActivity>(Intent(TestEnv.ctx, MainActivity::class.java)).use {
            onView(tagged("linked:${mine.id}")).perform(scrollTo()).check(matches(withText("From Jess · anyone can do it")))
        }
        ActivityScenario.launch<CheckinEditActivity>(CheckinEditActivity.intent(TestEnv.ctx, mine.id)).use {
            onView(tagged("checkin-name")).check(matches(not(isEnabled())))
            onView(tagged("checkin-description")).check(matches(not(isEnabled())))
            onView(tagged("linked-note")).check(matches(isDisplayed()))
            onView(tagged("share-with")).check(doesNotExist())
        }
    }

    @Test
    fun whoCanDoItOnASharedTasksPage() {
        connect(listOf(Library.task("t").copy(name = "Mow", enabled = true)))
        store.updateCheckin("t") { it.copy(sharedWith = setOf(link.id)) }
        ActivityScenario.launch<CheckinEditActivity>(CheckinEditActivity.intent(TestEnv.ctx, "t")).use {
            onView(tagged("assignee")).perform(scrollTo()).check(matches(withText("Who can do it: anyone")))
            onView(tagged("assignee")).perform(click())
            onView(tagged("assign:${link.id}")).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(scrollTo(), click())
            onView(tagged("assignee")).perform(scrollTo()).check(matches(withText("Who can do it: only Jess")))
        }
        assertEquals(link.id, store.checkin("t")!!.assignee)
        assertNotNull(store.checkin("t"))
    }
}

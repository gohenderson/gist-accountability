package dev.gist.checkin

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * Finding the Gist folder on the phone's storage (All files access, or a folder picked before).
 * Each profile's folder in it, My devices and People are tested on the JVM (core's GistFolderTest).
 */
@RunWith(AndroidJUnit4::class)
class GistFolderTest {
    @get:Rule
    val failureScreenshot = FailureScreenshot()

    private lateinit var dir: File
    private val ctx get() = TestEnv.ctx
    private val open: (String) -> LinkFolder = { FileFolder(File(it)) }
    private val gist get() = GistFolder(ctx, open)
    private val links get() = Connections(ctx, open)
    private val devices get() = Devices(ctx, open)

    @Before
    fun setUp() {
        clear()
        dir = File(ctx.cacheDir, "gist-${System.nanoTime()}").apply { mkdirs() }
        gist.root = dir.path
        links.myName = "Alex"
    }

    @After
    fun tearDown() {
        clear()
        dir.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    private fun clear() {
        for (p in listOf("gist-folder", "gist-links", "gist-devices")) Profiles.prefs(ctx, p).edit().clear().commit()
        Store(ctx).tracking = false
    }

    @Test
    fun foldersReachedWithTheOldFolderPickerAreReachedByPath() {
        fun tree(id: String, authority: String = "com.android.externalstorage.documents") =
            android.provider.DocumentsContract.buildTreeDocumentUri(authority, id).toString()
        // Its path keeps the folder's own case.
        assertEquals("/storage/emulated/0/gist/Work - k3f9/People/Jess", GistRoot.pathOfTree(tree("primary:gist") + "#Work - k3f9/People/Jess"))
        assertEquals("/storage/emulated/0/Gist", GistRoot.pathOfTree(tree("primary:Gist")))
        assertEquals("/storage/emulated/0/Gist/Work - k3f9/My devices",
            gist.pathOf(GistFolder.at(GistFolder.at(tree("primary:Gist"), "Work - k3f9"), "My devices")))
        for (other in listOf("primary:Documents/Gist", "primary:Gists", "1234-5678:Gist")) assertNull(other, GistRoot.pathOfTree(tree(other)))
        assertNull(GistRoot.pathOfTree(tree("primary:Gist", "com.example.docs")))
        assertNull(GistRoot.pathOfTree("/storage/emulated/0/Gist"))
        // And opened by path.
        assertTrue(LinkFolder.open(ctx, tree("primary:Gist") + "#Work - k3f9/My devices") is FileFolder)
        assertTrue(LinkFolder.open(ctx, "${dir.path}/My devices") is FileFolder)
        // The app's real access: not allowed in the tests.
        assertFalse(GistRoot.canReach(ctx))
    }

    /** As if All files access were on or off (changing it for real restarts the app). */
    private fun allFilesAccess(on: Boolean?) {
        GistRoot.accessForTests = on
    }

    @Test
    fun withAllFilesAccessGistFindsOrMakesTheGistFolder() {
        val storage = File(ctx.cacheDir, "storage-${System.nanoTime()}").apply { mkdirs() }
        val real = GistRoot.storage
        GistRoot.storage = storage
        try {
            allFilesAccess(false)
            assertFalse(GistRoot.canReach(ctx))
            assertNull("no access: nothing", GistRoot.dir(ctx))
            allFilesAccess(true)
            assertTrue(GistRoot.canReach(ctx))
            // One there already, in any case, is used.
            File(storage, "gIsT").mkdirs()
            assertEquals(File(storage, "gIsT"), GistRoot.dir(ctx))
            File(storage, "gIsT").delete()
            // Otherwise Gist makes it.
            assertEquals(File(storage, "Gist"), GistRoot.dir(ctx))
            assertTrue(File(storage, "Gist").isDirectory)
            assertNull(GistRoot.problem(ctx))
            gist.root = null
            assertEquals("${storage.path}/Gist/${gist.folderName()}", gist.root)
            // Where it can't be made, Gist says so.
            File(storage, "Gist").delete()
            storage.setWritable(false)
            assertNull(GistRoot.dir(ctx))
            assertTrue(GistRoot.problem(ctx)!!.contains("couldn't make"))
            storage.setWritable(true)
        } finally {
            GistRoot.storage = real
            allFilesAccess(null)
            storage.deleteRecursively()
        }
    }

    @Test
    fun withoutAccessGistAsksForTheGistFolder() {
        gist.root = null
        assertNull(gist.root)
        assertNull(gist.devices())
        assertTrue(gist.people().isEmpty())
        androidx.test.core.app.ActivityScenario.launch<ConnectionsActivity>(ConnectionsActivity.intent(ctx)).use {
            androidx.test.espresso.Espresso.onView(tagged("gist-folder-allow"))
                .check(androidx.test.espresso.assertion.ViewAssertions.matches(
                    androidx.test.espresso.matcher.ViewMatchers.withText("Allow access to the Gist folder…")))
            androidx.test.espresso.Espresso.onView(tagged("gist-folder")).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
        }
    }

}

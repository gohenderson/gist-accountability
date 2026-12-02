package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A profile's folder in the Gist folder, on the JVM: its name and code, My devices and a folder
 * per person under People, made when you set up or invite. The emulator's GistFolderTest has
 * finding the Gist folder on the phone's storage.
 */
class GistFolderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val profiles = mutableMapOf("" to "Personal")
    private lateinit var dir: File
    private lateinit var gistDir: File

    private fun gist(profile: String = "") =
        GistFolder(phone.db, profile, { gistDir.path }, { profiles }, { FileFolder(File(it)) })

    @Before
    fun setUp() {
        dir = tmp.newFolder("profile")
        gistDir = tmp.newFolder("Gist")
        gist().root = dir.path
    }

    @Test
    fun foldersInsideAreReachedByName() {
        assertEquals("content://x/tree/y#People/Jess", GistFolder.at("content://x/tree/y", "People/Jess"))
        assertEquals("content://x/tree/y#Gist/Work - abcd/People/Jess", GistFolder.at("content://x/tree/y#Gist/Work - abcd", "People/Jess"))
        assertEquals("/a/b/My devices", GistFolder.at("/a/b", "My devices"))
        assertEquals("${dir.path}/My devices", gist().devices())
        assertEquals("by path, as it is", "${dir.path}/People/Jess", gist().path("People/Jess"))
        // A folder inside another works as a folder of its own.
        val sub = SubFolder(FileFolder(dir), "People/Jess")
        sub.write("from-a/hello.json", "hi".toByteArray())
        assertEquals("hi", String(File(dir, "People/Jess/from-a/hello.json").readBytes()))
        assertEquals("hi", String(sub.read("from-a/hello.json")!!))
        assertEquals(listOf("from-a"), sub.names())
        sub.delete("from-a/hello.json")
        assertNull(sub.read("from-a/hello.json"))
    }

    @Test
    fun eachProfileHasItsOwnFolderInTheGistFolder() {
        // The name made safe for a folder, and a code from the profile's id: two names that
        // come out the same as folder names still get two folders.
        profiles.putAll(mapOf("a" to "John:", "b" to "John;", "c" to "john"))
        val names = listOf("a", "b", "c").map { gist(it).folderName() }
        names.take(2).forEach { assertTrue(it, it.matches(Regex("John - [a-km-np-z2-9]{4}"))) }
        assertTrue(names[2], names[2].startsWith("john - "))
        assertEquals("all different, whatever the case", 3, names.map { it.lowercase() }.toSet().size)
        names.forEach { LinkPath.parts(it) } // a folder name Gist accepts
        assertEquals("the same code every time", GistFolder.code("a", 4), names[0].takeLast(4))
        // Renaming the profile keeps its folder (whatever shares the folders in it points there).
        profiles["a"] = "Johnny"
        assertEquals(names[0], gist("a").folderName())
        profiles["d"] = "///"
        assertTrue(gist("d").folderName().startsWith("Profile - "))
        // In the Gist folder unless a test folder stands in.
        assertEquals("${gistDir.path}/${names[1]}", gist("b").root)
    }

    @Test
    fun eachPersonGetsTheirOwnFolder() {
        assertEquals("Jess", GistFolder.safeName("  Jess  "))
        assertEquals("Jo Ann", GistFolder.safeName("Jo/Ann"))
        assertEquals("x", GistFolder.safeName("../x"))
        val first = gist().newPerson("Jess")!!
        assertEquals("${dir.path}/People/Jess", first)
        phone.links.invite(first)
        assertEquals("${dir.path}/People/Jess 2", gist().newPerson("Jess"))
        assertEquals("taken whatever the case", "${dir.path}/People/jess 2", gist().newPerson("jess"))
        assertEquals("${dir.path}/People/Someone", gist().newPerson("///"))
        assertEquals(mapOf("Jess" to first), gist().people())
    }

    @Test
    fun yourDevicesSyncInMyDevices() {
        phone.store.checkins = listOf(phone.daily("a", "Alpha"))
        val loc = gist().devices()!!
        val devices = phone.devices
        devices.setUp(loc)
        assertTrue(File(dir, "My devices/${Devices.MARKER}").isFile)
        assertNotNull(Devices.groupOf(FileFolder(File(loc))))
        devices.sync()
        assertTrue(File(dir, "My devices/from-${devices.side}/snapshot.gist").isFile)
        assertFalse("not a person", gist().people().containsKey("My devices"))
    }

    @Test
    fun anInviteWaitsForItsFolder() {
        assertNull(gist().waiting)
        gist().waiting = "c:ABCD"
        gist().waitingConfirmed = true
        assertEquals("c:ABCD", gist().waiting)
        assertTrue(gist().waitingConfirmed)
        gist().waiting = "d:EFGH"
        assertFalse("a new one isn't confirmed yet", gist().waitingConfirmed)
        assertNull("each profile its own", gist("other").waiting)
    }
}

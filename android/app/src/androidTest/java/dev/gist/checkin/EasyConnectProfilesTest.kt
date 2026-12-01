package dev.gist.checkin

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket

/**
 * Two phones, each with two profiles and one Syncthing, connecting automatically again and
 * again: My devices for Personal, My devices for Work, and people's connections both ways.
 * After the first, the two Syncthings already know each other, so the one scanning a code
 * can't ask to connect under the code's tag: it offers the code's setup folder instead, and
 * that's what lets it in ([EasyConnect.acceptPending]). Two Syncthings on this phone stand in
 * for the two phones: Gist's own, in this process, and Syncthing's program ([PeerSyncthing]). (Skipped in builds without Syncthing.)
 */
@RunWith(AndroidJUnit4::class)
class EasyConnectProfilesTest {
    private val ctx get() = TestEnv.ctx
    private val root = File(TestEnv.ctx.cacheDir, "easy-profiles-test")
    private lateinit var a: SyncthingEngine
    private lateinit var b: Syncthing
    private var portA = 0
    private var portB = 0

    /** Phone A's profiles (its codes are shown from these), and phone B's Work. */
    private lateinit var aPersonal: Context
    private lateinit var aWork: Context
    private lateinit var bWork: Context

    @Before
    fun setUp() {
        TestEnv.reset(emptyList())
        root.deleteRecursively()
        SyncthingEngine.shared(ctx).stop() // one Syncthing per process: A, here
        a = SyncthingEngine(ctx, File(root, "a-home"))
        b = PeerSyncthing(ctx, File(root, "b-home"))
        aPersonal = ctx
        aWork = Profiles.scoped(ctx, Profiles.add(ctx, "Work").id)
        bWork = Profiles.scoped(ctx, Profiles.add(ctx, "B's Work").id)
        for (p in listOf(aPersonal, aWork, bWork)) Profiles.prefs(p, "gist-easy").edit().clear().commit()
    }

    @After
    fun tearDown() {
        runCatching { a.stop() }
        runCatching { b.stop() }
        for (p in listOf(aPersonal, aWork, bWork)) runCatching { Profiles.prefs(p, "gist-easy").edit().clear().commit() }
        root.deleteRecursively()
        TestEnv.reset(emptyList())
    }

    /** Only here, on this phone: a fixed listen address, and no discovery, relays or reporting. */
    private fun local(engine: Syncthing): Int {
        val port = ServerSocket(0).use { it.localPort }
        engine.setOptions(JSONObject()
            .put("listenAddresses", JSONArray(listOf("tcp://127.0.0.1:$port")))
            .put("globalAnnounceEnabled", false)
            .put("localAnnounceEnabled", false)
            .put("relaysEnabled", false)
            .put("natEnabled", false)
            .put("urAccepted", -1)
            .put("crashReportingEnabled", false)
            .put("reconnectionIntervalS", 5))
        return port
    }

    private fun <T> eventually(timeoutMs: Long, what: String, block: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            runCatching(block).getOrNull()?.let { return it }
            Thread.sleep(500)
        }
        throw AssertionError("$what: not within ${timeoutMs / 1000} s. A: ${a.tail(8)} | B: ${b.tail(8)}")
    }

    /**
     * One automatic connection, the whole way: [shower] (in profile [showing]) shows a code for
     * [folder] in [kind] ('d' My devices, 'c' a person), [scanner] scans it, reaches the setup
     * folder, reads the preview and says yes; then a file in the shower's folder ([from]) arrives
     * in the scanner's ([to]).
     */
    private fun connect(
        name: String, shower: Syncthing, showerPort: Int, showing: Context, scanner: Syncthing,
        kind: Char, folder: String, from: File, to: File,
    ) {
        val t0 = System.currentTimeMillis()
        val showerId = shower.deviceId()
        val scannerId = scanner.deviceId()
        val token = LinkInvites.newToken()
        val tag = EasyConnect.tag(token)
        val setup = EasyConnect.setupId(tag)
        val showerDir = File(root, "$name-setup-shower")
        val scannerDir = File(root, "$name-setup-scanner")
        val addresses = listOf("tcp://127.0.0.1:$showerPort")

        // Shows the code: the folder (with nobody yet), the setup folder with its preview, the open code.
        EasyConnect.offerFolder(shower, folder, "Gist · $name", from.path)
        File(from, "$name.json").writeText("""{"folder": "$name"}""")
        EasyConnect.makeSetup(shower, showerDir, setup, ConnectPreview(name = name, device = "Phone"))
        EasyConnect.addOffer(showing, tag, folder, System.currentTimeMillis() + LinkInvites.VALID_MS, setup, kind)
        val code = EasyConnect.Code(LinkInvite(kind, LinkInvites.fingerprint("key-$name"), token), showerId, folder)

        // Scans it: the setup folder only, until it's let in and has seen the preview.
        EasyConnect.reach(scanner, code, scannerDir, addresses)
        eventually(90_000, "$name: let into the setup folder") {
            EasyConnect.tickOffers(showing, shower) { showerDir }
            scannerId.takeIf { it in shower.folderDevices()[setup].orEmpty() }
        }
        assertFalse("$name: not the real folder yet", scannerId in shower.folderDevices()[folder].orEmpty())
        assertEquals(name, eventually(90_000, "$name: the preview arrives") { EasyConnect.previewIn(scannerDir) }.name)

        // Yes: the real folder is shared, and its file arrives.
        val answering = Thread {
            EasyConnect.answer(scanner, code, scannerDir, yes = true, waitMs = 30_000) {
                EasyConnect.joinFolder(scanner, showerId, folder, "Gist · $name", to.path, tag, addresses)
            }
        }
        answering.start()
        assertEquals("yes", eventually(90_000, "$name: the answer arrives") {
            EasyConnect.tickOffers(showing, shower) { showerDir }
            EasyConnect.takeResult(showing, folder)
        })
        answering.join(60_000)
        assertTrue("$name: shared with the scanner", scannerId in shower.folderDevices()[folder].orEmpty())
        assertEquals("""{"folder": "$name"}""", eventually(120_000, "$name: its file on the other phone") {
            File(to, "$name.json").takeIf { it.isFile }?.readText()
        })
        assertTrue("$name: no code left open", EasyConnect.takeResult(showing, folder) == null)
        Log.i("EasyConnectProfilesTest", "$name connected in ${System.currentTimeMillis() - t0} ms")
    }

    @Test
    fun twoPhonesWithTwoProfilesConnectEveryWay() {
        assumeTrue("this build has no Syncthing", a.available && b.available)
        a.start()
        b.start()
        portA = local(a)
        portB = local(b)
        val gist = { phone: String, profile: String, sub: String -> File(root, "$phone/$profile/$sub").apply { mkdirs() } }

        // 1. Personal's My devices: the first time, B is new to A and asks to connect by the tag.
        val personal = EasyConnect.folderId("personalgroup")
        connect("personal-devices", a, portA, aPersonal, b, 'd', personal,
            gist("a", "Personal", "My devices"), gist("b", "Personal", "My devices"))

        // 2. Work's My devices: A and B know each other now, so B is let in by offering the setup folder.
        val work = EasyConnect.folderId("workgroup")
        connect("work-devices", a, portA, aWork, b, 'd', work,
            gist("a", "Work", "My devices"), gist("b", "Work", "My devices"))

        // 3. A person, shown from A's Personal, scanned on B.
        val jess = EasyConnect.linkFolderId("linkjess")
        connect("person-a-to-b", a, portA, aPersonal, b, 'c', jess,
            gist("a", "Personal", "People/Jess"), gist("b", "Personal", "People/Greg"))

        // 4. A person the other way: shown from B's Work, scanned on A.
        val sam = EasyConnect.linkFolderId("linksam")
        connect("person-b-to-a", b, portB, bWork, a, 'c', sam,
            gist("b", "Work", "People/Sam"), gist("a", "Work", "People/Alex"))

        // Each folder with just the other phone, and nothing in the wrong profile's folder.
        val idA = a.deviceId()
        val idB = b.deviceId()
        for (f in listOf(personal, work, jess)) assertEquals(f, listOf(idB), a.folderDevices()[f].orEmpty().filter { it != idA })
        assertEquals(listOf(idA), b.folderDevices()[sam].orEmpty().filter { it != idB })
        assertFalse(File(root, "b/Work/My devices/personal-devices.json").exists())
        assertFalse(File(root, "b/Personal/My devices/work-devices.json").exists())
        assertFalse(File(root, "b/Personal/People/Greg/person-b-to-a.json").exists())
    }

    @Test
    fun aKnownDeviceOfferingAnotherFolderIsntLetIn() {
        assumeTrue("this build has no Syncthing", a.available && b.available)
        a.start()
        b.start()
        portA = local(a)
        local(b)
        val first = EasyConnect.folderId("first")
        connect("first", a, portA, aPersonal, b, 'd', first,
            File(root, "a/first").apply { mkdirs() }, File(root, "b/first").apply { mkdirs() })

        // A second code's setup folder on A; B offers a different folder (it doesn't have the code).
        val tag = EasyConnect.tag(LinkInvites.newToken())
        val setup = EasyConnect.setupId(tag)
        EasyConnect.makeSetup(a, File(root, "a-setup-second"), setup, ConnectPreview(name = "second"))
        val idA = a.deviceId()
        val idB = b.deviceId()
        b.shareFolder("gist-hs-guessed", "Gist · setting up", File(root, "b-guess").apply { mkdirs() }.path, listOf(idA))
        eventually(60_000, "B's offer reaches A") { a.pendingFolders()["gist-hs-guessed"]?.takeIf { idB in it } }
        assertTrue(EasyConnect.acceptPending(a, tag, setup).isEmpty())
        assertFalse(idB in a.folderDevices()[setup].orEmpty())
    }
}

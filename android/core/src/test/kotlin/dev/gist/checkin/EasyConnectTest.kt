package dev.gist.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Automatic connections on the JVM, with Syncthing in memory: showing a code (the folder and a
 * setup folder shared, the code remembered), letting in only the device going by the code's
 * tag, its yes (the folder shared) or no (the code withdrawn), scanning (reach, the preview,
 * the answer, joining, giving up), unsharing, and the bookkeeping. The emulator's EasyConnect
 * tests run two real Syncthings.
 */
class EasyConnectTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Syncthing in memory: what Gist asked of it, and what other devices did. */
    class FakeSyncthing(private val me: String = ME) : Syncthing {
        override val available = true
        override var running = true
        var givenName = ""
        val known = mutableMapOf<String, String>()
        val folders = mutableMapOf<String, Pair<String, MutableList<String>>>() // id → (path, devices)
        val pending = mutableMapOf<String, String>()
        val pendingFolders = mutableMapOf<String, List<String>>()
        val online = mutableSetOf<String>()
        val scanned = mutableListOf<String>()

        override fun start() { running = true }
        override fun stop() { running = false }
        override fun deviceId() = me
        override fun version() = "v2.1.7"
        override fun setOptions(changes: JSONObject) {}
        override fun setName(name: String) { givenName = name }
        override fun devices(): Map<String, String> = known
        override fun addDevice(id: String, name: String, addresses: List<String>) {
            known[id] = name
            pending.remove(id)
        }
        override fun removeDevice(id: String) { known.remove(id) }
        override fun shareFolder(id: String, label: String, path: String, devices: List<String>) {
            val f = folders.getOrPut(id) { path to mutableListOf() }
            devices.forEach { if (it !in f.second) f.second += it }
        }
        override fun removeFolder(id: String) { folders.remove(id) }
        override fun folderDevices(): Map<String, List<String>> = folders.mapValues { it.value.second.toList() }
        override fun pendingDevices(): Map<String, String> = pending
        override fun pendingFolders(): Map<String, List<String>> = pendingFolders
        override fun connected(): Set<String> = online
        override fun completion(folder: String, device: String) = 100.0
        override fun scan(id: String) { scanned += id }
        override fun tail(lines: Int) = ""
    }

    companion object {
        /** A device ID in Syncthing's form, so a code with it parses. */
        const val ME = "MFZWI3D-BONSGYC-YLTMRWG-C43ENR5-QXGZDMM-FZWI3DP-BONSGYY-LTMRWAD"
    }

    private val clock = TestClock(1_800_000_000_000)
    private val db = GistDb(JdbcSql.open())
    private val ec by lazy { EasyConnect(db, "", tmp.newFolder("handshake"), clock) }
    private val engine = FakeSyncthing()
    private val invite = LinkInvite('d', ByteArray(LinkInvites.FINGERPRINT) { 1 }, ByteArray(LinkInvites.TOKEN) { 2 })
    private val tag get() = EasyConnect.tag(invite.token)
    private val setup get() = EasyConnect.setupId(tag)
    private val them = "THEM"

    private fun showDevicesCode(): EasyConnect.Code {
        val path = tmp.newFolder("My devices").path
        return ec.offerDevices(engine, invite, clock.now() + LinkInvites.VALID_MS, "group1", path, EasyConnect.devicesLabel("Personal"),
            ConnectPreview(name = "Alex", device = "Pixel"))
    }

    /** The device that scanned the code answers [yes] in the setup folder. */
    private fun theyAnswer(yes: Boolean, device: String = them) {
        File(ec.setupDir(setup), Handshake.answerFile(device))
            .writeText(JSONObject().put("device", device).put("answer", if (yes) "yes" else "no").toString())
    }

    @Test
    fun showingACodeSharesTheFolderAndASetupFolderWithNobody() {
        val code = showDevicesCode()
        assertEquals(EasyConnect.folderId("group1"), code.folderId)
        assertEquals(ME, code.deviceId)
        assertEquals(code.qr, EasyConnect.Code.parse(code.qr)!!.qr)
        assertEquals(emptyList<String>(), engine.folderDevices()[code.folderId])
        assertEquals(emptyList<String>(), engine.folderDevices()[setup])
        assertEquals("Alex", EasyConnect.previewIn(ec.setupDir(setup))!!.name)
        assertTrue(ec.isAuto(code.folderId))
        assertEquals(listOf(code.folderId), ec.openOffers().map { it.folder })
        clock.advance(LinkInvites.VALID_MS + 1)
        assertTrue("expired", ec.openOffers().isEmpty())
    }

    @Test
    fun onlyTheDeviceGoingByTheCodesTagIsLetIn() {
        showDevicesCode()
        engine.pending["EVE"] = "gist-ec-someoneelse"
        engine.pending[them] = tag
        ec.tickOffers(engine)
        assertEquals(listOf(them), engine.folderDevices()[setup])
        assertTrue("Eve waits", "EVE" in engine.pending)
        assertEquals("not the real folder yet", emptyList<String>(), engine.folderDevices()[EasyConnect.folderId("group1")])
    }

    @Test
    fun aDeviceAlreadyKnownIsLetInByOfferingTheSetupFolder() {
        showDevicesCode()
        engine.known[them] = "Gist"
        engine.pendingFolders[setup] = listOf(them, "STRANGER")
        assertEquals(listOf(them), EasyConnect.acceptPending(engine, tag, setup))
        assertEquals(listOf(them), engine.folderDevices()[setup])
    }

    @Test
    fun aYesSharesTheFolderAndTheSetupGoes() {
        val code = showDevicesCode()
        engine.pending[them] = tag
        ec.tickOffers(engine)
        theyAnswer(yes = false, device = "EVE") // not a member: ignored
        theyAnswer(yes = true)
        assertTrue("nothing turned down", ec.tickOffers(engine).isEmpty())
        assertEquals(listOf(them), engine.folderDevices()[code.folderId])
        assertNull(engine.folderDevices()[setup])
        assertFalse(ec.setupDir(setup).exists())
        assertEquals("yes", ec.takeResult(code.folderId))
        assertNull("once", ec.takeResult(code.folderId))
        assertTrue(ec.openOffers().isEmpty())
    }

    @Test
    fun aNoWithdrawsTheCodeAndForgetsTheDevice() {
        val person = ec.offerPerson(engine, LinkInvite('c', invite.fingerprint, invite.token), clock.now() + 60_000, "link1", tmp.newFolder("Jess").path,
            "Gist · Jess", ConnectPreview(name = "Alex"), "  Alex ")
        assertEquals("Alex", person.name)
        engine.pending[them] = tag
        ec.tickOffers(engine)
        theyAnswer(yes = false)
        val declined = ec.tickOffers(engine)
        assertEquals("for the app to remove the connection", listOf("link1"), declined.map { it.link })
        assertNull("the person's folder unshared", engine.folderDevices()[EasyConnect.linkFolderId("link1")])
        assertFalse(ec.isAuto(EasyConnect.linkFolderId("link1")))
        assertFalse("shares nothing now", them in engine.known)
        assertEquals("no", ec.takeResult(EasyConnect.linkFolderId("link1")))
    }

    @Test
    fun withdrawingACodeDropsItsSetupAndWhoOnlySharedThat() {
        val code = showDevicesCode()
        engine.pending[them] = tag
        ec.tickOffers(engine)
        ec.cancelOffer(engine, code.folderId)
        assertTrue(ec.openOffers().isEmpty())
        assertNull(engine.folderDevices()[setup])
        assertFalse(them in engine.known)
        assertNull("nothing left to withdraw", ec.withdraw(code.folderId))
    }

    @Test
    fun scanningReachesTheSetupFolderOnlyThenAnswers() {
        val scanner = FakeSyncthing("SCANNER")
        val code = EasyConnect.Code(invite, "SHOWER", EasyConnect.folderId("group1"))
        ec.reach(scanner, code)
        assertEquals(tag, scanner.givenName)
        assertEquals(listOf("SHOWER"), scanner.folderDevices()[setup])
        assertNull(scanner.folderDevices()[code.folderId])
        assertNull("not arrived yet", ec.preview(code))
        File(ec.setupDir(setup), Handshake.OFFER).writeText(ConnectPreview(name = "Alex").encode())
        assertEquals("Alex", ec.preview(code)!!.name)
        var joined = false
        scanner.online += "SHOWER"
        assertTrue("heard", ec.answer(scanner, code, yes = true, waitMs = 3_000) { joined = true; ec.join(scanner, code, tmp.newFolder("mine").path, "Gist") })
        assertTrue(joined)
        assertEquals(listOf("SHOWER"), scanner.folderDevices()[code.folderId])
        assertTrue(ec.isAuto(code.folderId))
        assertNull("the setup folder goes", scanner.folderDevices()[setup])
        assertEquals(listOf(setup), scanner.scanned)
    }

    @Test
    fun givingUpDropsTheSetupFolderAndTheDevice() {
        val scanner = FakeSyncthing("SCANNER")
        val code = EasyConnect.Code(invite, "SHOWER", EasyConnect.folderId("group1"))
        ec.reach(scanner, code)
        ec.abandon(scanner, code)
        assertNull(scanner.folderDevices()[setup])
        assertFalse("SHOWER" in scanner.known)
        assertFalse(ec.setupDir(setup).exists())
        ec.reach(scanner, code)
        ec.abandon(null, code) // not running: just the files
        assertFalse(ec.setupDir(setup).exists())
    }

    @Test
    fun unsharingForgetsOnlyDevicesSharingNothingElse() {
        engine.known["A"] = "A"
        engine.known["B"] = "B"
        engine.shareFolder("f1", "", "/x", listOf("A", "B"))
        engine.shareFolder("f2", "", "/y", listOf("B"))
        ec.markAuto("f1", true)
        ec.unshare(engine, "f1")
        assertNull(engine.folderDevices()["f1"])
        assertEquals(setOf("B"), engine.known.keys)
        assertFalse(ec.isAuto("f1"))
        ec.markAuto("f2", true)
        ec.unshare(null, "f2")
        assertFalse("off: only no longer automatic", ec.isAuto("f2"))
        assertTrue(engine.folderDevices().containsKey("f2"))
    }

    @Test
    fun namesAndIdsAsOnTheIPhone() {
        assertTrue(tag.matches(Regex("gist-ec-[a-z2-7]{12}")))
        assertEquals("gist-hs-" + tag.removePrefix("gist-ec-"), setup)
        assertEquals("gist-devices-abc", EasyConnect.folderId("a-b/c"))
        assertEquals("gist-link-l1", EasyConnect.linkFolderId("l-1"))
        assertEquals("Gist · My devices (Work)", EasyConnect.devicesLabel("Work"))
        assertEquals("Automatic connections are on: connected to 1 other device", EasyConnect.status(1))
        assertTrue(EasyConnect.status(0).contains("not connected"))
        ec.addResult("old", "yes")
        clock.advance(11 * 60_000)
        ec.addResult("new", "no")
        assertNull("results last ten minutes", ec.takeResult("old"))
        assertEquals("no", ec.takeResult("new"))
    }
}

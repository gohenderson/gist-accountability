package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/**
 * Your own devices kept in step on the JVM: joining, edits, deletions, answers, order,
 * settings, the profile's picture, media, leaving and removing devices, and tidying the
 * folder. The test plays your tablet (another device) through the protocol, in a plain
 * folder. The emulator's DevicesTest has the pages, Ring on this device and real pictures.
 */
class DevicesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val devices get() = phone.devices
    private val store get() = phone.store
    private val host get() = phone.host
    private val devPrefs get() = phone.db.prefs("", Devices.PREFS)
    private lateinit var dir: File
    private val tab = "tablet"
    private val tabKeys = LinkCrypto.newKeyPair()
    private var tabSeq = 0
    private var tabSent = mapOf<String, String>()

    @Before
    fun setUp() {
        dir = tmp.newFolder("devices")
    }

    private val f get() = FileFolder(dir)
    private fun group() = JSONObject(String(File(dir, Devices.MARKER).readBytes())).getString("group")
    private fun now() = phone.clock.now()

    /** The tablet joins the devices this phone set up, and gets the key once the phone lets it in. */
    private fun tabletJoins(): ByteArray = deviceJoins(tab, tabKeys, "Tablet")

    /** Another device [s] joins with an invite from this phone and is let in: the key it gets. */
    private fun deviceJoins(s: String, keys: Pair<String, String>, name: String = s): ByteArray {
        val inv = devices.invitation()!!.first
        val now = now()
        LinkProtocol.writeHello(f, LinkHello(s, name, keys.first, LinkInvites.proof(inv.token, group(), s, keys.first, now), now))
        devices.sync()
        val phone = LinkProtocol.hello(f, devices.side)!!
        val file = "from-${devices.side}/key-$s.gist"
        return Devices.keyOf(LinkCrypto.open(LinkCrypto.sharedKey(keys.second, phone.key, group()), "${group()}/$file", f.read(file)!!)!!)!!
    }

    /** The tablet publishes [items] (everything it has now). */
    private fun tabletHas(key: ByteArray, items: Map<String, String>) {
        val (set, removed) = LinkProtocol.diff(tabSent, items)
        tabSeq++
        LinkProtocol.publish(f, group(), tab, key, tabSeq, set, removed, items)
        tabSent = items
    }

    private fun phoneHas(key: ByteArray) = LinkProtocol.receive(f, group(), devices.side, key, 0, emptyMap()).second

    private fun json(c: Checkin) = store.checkinToJson(c).toString()

    /** The tablet set up "g1", with [key]; this phone joins, and the tablet lets it in. */
    private fun joinTheTablets(key: ByteArray) {
        assertNull(devices.join(dir.path, LinkInvite('d', LinkInvites.fingerprint(tabKeys.first), LinkInvites.newToken())))
        val phone = LinkProtocol.hello(f, devices.side)!!
        val name = "from-$tab/key-${devices.side}.gist"
        f.write(name, LinkCrypto.seal(LinkCrypto.sharedKey(tabKeys.second, phone.key, "g1"), "g1/$name", key))
    }

    private fun tabletSetUp(): ByteArray {
        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        f.write(Devices.MARKER, JSONObject().put("format", Devices.FORMAT).put("group", "g1").toString().toByteArray())
        LinkProtocol.writeHello(f, LinkHello(tab, "Tablet", tabKeys.first))
        return key
    }

    @Test
    fun aJoiningDeviceIsLetInAndGetsEverything() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        devices.setUp(dir.path)
        assertTrue(devices.ready)
        assertTrue(store.tracking)
        val key = tabletJoins()
        assertEquals(32, key.size)
        devices.sync()
        val mine = phoneHas(key)
        assertEquals("Daily", JSONObject(mine.getValue("c:c")).getString("name"))
        assertEquals(listOf("Tablet"), devices.others().map { it.second })
        assertEquals(LinkCrypto.code(tabKeys.first, LinkProtocol.hello(f, devices.side)!!.key), devices.others().single().third)
    }

    @Test
    fun thisDeviceGoesByItsModelUntilNamed() {
        assertEquals("Pixel", devices.name)
        assertFalse(devices.named)
        devices.name = "  Kitchen tablet "
        assertEquals("Kitchen tablet", devices.name)
        assertTrue(devices.named)
    }

    @Test
    fun aDeviceCardSaysHowFarBehindItIsAndWhenItWasLastHeardFrom() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        // The tablet hasn't read anything yet: everything this phone wrote is still to read.
        val before = devices.status(tab)
        assertTrue("behind before reading", before.behind > 0)
        assertTrue(before.text().contains("behind"))
        // It reads, says how far, and writes something of its own an hour ago.
        val (got, _) = LinkProtocol.receive(f, group(), devices.side, key, 0, emptyMap())
        LinkProtocol.writeReceipts(f, tab, mapOf(devices.side to got))
        tabletHas(key, mapOf("c:t" to json(phone.daily("t", "Tablet's"))))
        val hourAgo = System.currentTimeMillis() - 3_600_000L
        File(dir, "from-$tab").listFiles()!!.forEach { it.setLastModified(hourAgo) }
        val after = devices.status(tab)
        assertEquals(0, after.behind)
        assertEquals(hourAgo / 1000, after.heard!! / 1000)
        assertTrue(after.text(), after.text().startsWith("Up to date · heard from "))
        // A new change here: one behind again.
        phone.clock.advance(1000)
        store.updateCheckin("c") { it.copy(name = "Daily 2") }
        devices.sync()
        assertEquals(1, devices.status(tab).behind)
        assertTrue(devices.status(tab).text().startsWith("1 change behind"))
    }

    private fun picture(jpeg: ByteArray, at: Long) =
        JSONObject().put("jpg", Base64.getEncoder().encodeToString(jpeg)).put("at", at).toString()

    @Test
    fun theProfilePictureGoesBothWaysAndTheLaterChangeWins() {
        host.picture = "green".toByteArray()
        host.pictureAt = now() - 5000
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        val sent = JSONObject(phoneHas(key).getValue(Devices.PICTURE))
        assertEquals(host.pictureAt, sent.getLong("at"))
        assertEquals("green", String(Base64.getDecoder().decode(sent.getString("jpg"))))
        // An older one from the tablet loses; a newer one wins.
        tabletHas(key, mapOf(Devices.PICTURE to picture("red".toByteArray(), host.pictureAt - 1000)))
        devices.sync()
        assertEquals("green", String(host.picture!!))
        val later = now() + 60_000
        tabletHas(key, mapOf(Devices.PICTURE to picture("blue".toByteArray(), later)))
        assertTrue(devices.sync())
        assertEquals("blue", String(host.picture!!))
        assertEquals(later, host.pictureAt)
        // Removed there: removed here.
        tabletHas(key, mapOf(Devices.PICTURE to JSONObject().put("jpg", "").put("at", later + 1).toString()))
        assertTrue(devices.sync())
        assertNull(host.picture)
        // Not base64: ignored.
        tabletHas(key, mapOf(Devices.PICTURE to JSONObject().put("jpg", "%%%").put("at", later + 2).toString()))
        devices.sync()
        assertEquals(later + 1, host.pictureAt)
    }

    @Test
    fun startedOverOnAnotherDeviceThisOneStopsSyncingAndKeepsItsData() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        devices.setUp(dir.path)
        tabletJoins()
        devices.sync()
        val mine = devices.side
        val old = devices.group!!
        // The tablet starts My devices over: a new group, without this device.
        f.write(Devices.MARKER, JSONObject().put("format", "gist-devices").put("version", 1).put("group", "newgroup0000").toString().toByteArray())
        assertTrue(devices.sync())
        assertNull(devices.folder)
        assertNull("its files are gone", LinkProtocol.hello(f, mine))
        assertEquals(listOf("Daily"), store.checkins.map { it.name })
        assertEquals("its automatic connection stops", listOf(old), host.left)
    }

    @Test
    fun startingOverClearsTheOldGroupButNotTheSyncAppsFiles() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        devices.setUp(dir.path)
        tabletJoins()
        devices.sync()
        val old = devices.group
        File(dir, ".stfolder").mkdirs()
        assertEquals(listOf("Tablet"), Devices.othersIn(f).filter { it == "Tablet" })
        devices.leave()
        devices.startOver(dir.path)
        assertNotEquals(old, devices.group)
        assertEquals(devices.group, Devices.groupOf(f))
        assertEquals("only this device, in the new group", listOf(devices.name), Devices.othersIn(f))
        assertTrue(File(dir, ".stfolder").isDirectory)
        assertEquals(setOf(Devices.MARKER, "from-${devices.side}", ".stfolder"), dir.list()!!.toSet())
    }

    @Test
    fun joiningTakesInWhatTheOtherDeviceHas() {
        // The tablet set up; this phone joins.
        store.checkins = listOf(phone.daily("p", "Phone's own"))
        val key = tabletSetUp()
        tabletHas(key, mapOf("c:t" to json(phone.daily("t", "Tablet's").copy(updatedAt = 5L))))
        assertNull(devices.join(dir.path, LinkInvite('d', LinkInvites.fingerprint(tabKeys.first), LinkInvites.newToken())))
        assertFalse("waiting to be let in", devices.ready)
        devices.sync()
        assertFalse(devices.ready)
        // The tablet lets it in.
        val phone = LinkProtocol.hello(f, devices.side)!!
        val name = "from-$tab/key-${devices.side}.gist"
        f.write(name, LinkCrypto.seal(LinkCrypto.sharedKey(tabKeys.second, phone.key, "g1"), "g1/$name", key))
        assertTrue(devices.sync())
        assertTrue(devices.ready)
        assertEquals(setOf("p", "t"), store.checkins.map { it.id }.toSet())
        assertTrue("its alarms are set", "t" in host.alarms.scheduled)
    }

    @Test
    fun theLaterEditWinsAndDeletionsGoEverywhere() {
        store.checkins = listOf(phone.daily("a", "Alpha"), phone.daily("b", "Beta"))
        host.file("b", "photo-0.jpg").writeText("b's photo")
        devices.setUp(dir.path)
        // Edits are stamped once syncing's on.
        store.updateCheckin("a") { it.copy(name = "Alpha 2") }
        val stamped = store.checkin("a")!!.updatedAt!!
        val key = tabletJoins()
        // An older edit from the tablet loses; a newer one wins.
        tabletHas(key, mapOf("c:a" to json(store.checkin("a")!!.copy(name = "Old", updatedAt = stamped - 1000))))
        devices.sync()
        assertEquals("Alpha 2", store.checkin("a")!!.name)
        tabletHas(key, mapOf("c:a" to json(store.checkin("a")!!.copy(name = "Alpha 3", updatedAt = stamped + 1000))))
        devices.sync()
        assertEquals("Alpha 3", store.checkin("a")!!.name)
        // Deleted on the tablet: gone here too, with its alarms and media.
        tabletHas(key, mapOf("d:b" to JSONObject().put("at", now() + 1000).toString()))
        devices.sync()
        assertNull(store.checkin("b"))
        assertTrue("b" in host.alarms.cancelled)
        assertFalse(File(host.media, "b").exists())
        // Deleted here: the tablet hears.
        store.checkins = store.checkins.filter { it.id != "a" }
        devices.sync()
        assertNotNull(phoneHas(key)["d:a"])
    }

    @Test
    fun answeredOnAnotherDeviceStopsWaitingHere() {
        store.checkins = listOf(phone.daily("c", "Daily"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        val day = Days.today()
        store.markRang(day, "c", "12:00")
        store.addPending(Pending("c", day, "12:00"))
        // The tablet answered it.
        val answered = JSONObject().put("c", JSONObject().put("12:00",
            JSONObject().put("s", SlotResult.DONE).put("a", JSONObject()).put("early", false).put("w", now())))
        tabletHas(key, mapOf("r:$day" to answered.toString()))
        assertTrue(devices.sync())
        assertEquals(SlotResult.DONE, store.result(day, "c", "12:00")!!.status)
        assertTrue("not waiting here any more", store.pending.none { it.checkinId == "c" })
        assertEquals("and it stops ringing", listOf(Pending("c", day, "12:00")), host.answered)
        // An older "rang" from elsewhere doesn't undo an answer.
        tabletHas(key, mapOf("r:$day" to JSONObject().put("c", JSONObject().put("12:00",
            JSONObject().put("s", SlotResult.RANG).put("a", JSONObject()).put("w", now() + 5000))).toString()))
        devices.sync()
        assertEquals(SlotResult.DONE, store.result(day, "c", "12:00")!!.status)
    }

    @Test
    fun readChangesAreCleanedOut() {
        val key = LinkCrypto.hkdf("s".toByteArray(), "l".toByteArray(), "i".toByteArray(), 32)
        for (n in 1..3) LinkProtocol.publish(f, "l", "me", key, n, mapOf("x" to """{"n":$n}"""), emptyList(), mapOf("x" to """{"n":$n}"""))
        assertEquals("nobody's read anything", 0, LinkProtocol.cleanUp(f, "me", listOf("you")))
        LinkProtocol.writeReceipts(f, "you", mapOf("me" to 2))
        assertEquals(2, LinkProtocol.readUpTo(f, "you", "me"))
        assertEquals(2, LinkProtocol.cleanUp(f, "me", listOf("you")))
        assertEquals(listOf("000003.gist", "snapshot.gist"), f.names("from-me").filter { !it.startsWith(".") && it.endsWith(".gist") }.sorted())
        // Someone new (or far behind) still catches up, from the snapshot.
        val (seq, items) = LinkProtocol.receive(f, "l", "me", key, 0, emptyMap())
        assertEquals(3, seq)
        assertEquals(3, JSONObject(items.getValue("x")).getInt("n"))
        // Two readers: only what both have read goes.
        LinkProtocol.publish(f, "l", "me", key, 4, mapOf("x" to """{"n":4}"""), emptyList(), mapOf("x" to """{"n":4}"""))
        LinkProtocol.writeReceipts(f, "you", mapOf("me" to 4))
        LinkProtocol.writeReceipts(f, "other", mapOf("me" to 3))
        assertEquals(1, LinkProtocol.cleanUp(f, "me", listOf("you", "other")))
        assertTrue(f.names("from-me").contains("000004.gist"))
    }

    private fun setting(v: String, at: Long) = JSONObject().put("v", v).put("at", at).toString()
    private fun order(ids: List<String>, at: Long) = JSONObject().put("ids", JSONArray(ids)).put("at", at).toString()
    private fun ids(json: String) = JSONObject(json).getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } }

    @Test
    fun theOrderAndSettingsGoToDevicesThatJoin() {
        store.checkins = listOf(phone.daily("a", "Alpha"), phone.daily("b", "Beta"))
        store.theme = Store.THEME_DARK
        store.setSortFor(Store.TAB_TASKS, Grouping.SORTS.last())
        store.collapsed = setOf("Home")
        store.ringHere = false
        store.startTab = Store.TAB_TASKS
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        val mine = phoneHas(key)
        assertEquals(listOf("a", "b"), ids(mine.getValue("o:list")))
        assertEquals(Store.THEME_DARK.toString(), JSONObject(mine.getValue("s:theme")).getString("v"))
        assertEquals(JSONObject.quote(Grouping.SORTS.last()), JSONObject(mine.getValue("s:sort.tasks")).getString("v"))
        assertEquals("[\"Home\"]", JSONObject(mine.getValue("s:collapsedGroups")).getString("v"))
        assertFalse("per device", mine.keys.any { it.contains("ringHere") || it.contains("startTab") || it.contains("expanded") })
        assertFalse("not changed: not sent", mine.containsKey("s:pauseSeconds"))
    }

    @Test
    fun theLaterReorderWins() {
        store.checkins = listOf(phone.daily("a", "Alpha"), phone.daily("b", "Beta"), phone.daily("c", "Gamma"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        // Reordered here: sent.
        store.reorder(listOf("c", "a", "b"))
        val at = store.orderAt
        devices.sync()
        assertEquals(listOf("c", "a", "b"), ids(phoneHas(key).getValue("o:list")))
        // An edit or a new one isn't a reorder.
        phone.clock.advance(1000)
        store.updateCheckin("a") { it.copy(name = "Alpha 2") }
        store.checkins = store.checkins + phone.daily("n", "New")
        assertEquals(at, store.orderAt)
        // An older order from the tablet: ignored.
        tabletHas(key, mapOf("o:list" to order(listOf("a", "b", "c"), at - 1000)))
        devices.sync()
        assertEquals(listOf("c", "a", "b", "n"), store.checkins.map { it.id })
        // A later one, with a check-in this phone hasn't heard of yet: taken; the rest keep their order after.
        tabletHas(key, mapOf(
            "o:list" to order(listOf("t", "b", "c", "a"), at + 2000),
            "c:t" to json(phone.daily("t", "Tablet's").copy(updatedAt = at + 2000)),
        ))
        assertTrue(devices.sync())
        assertEquals(listOf("t", "b", "c", "a", "n"), store.checkins.map { it.id })
        assertEquals("theirs, not now", at + 2000, store.orderAt)
        assertEquals("Alpha 2", store.checkins.first { it.id == "a" }.name)
    }

    @Test
    fun theLaterChangeOfEachSettingWins() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        store.theme = Store.THEME_LIGHT
        store.pauseSeconds = Store.PAUSE_CHOICES.last()
        val startTab = store.startTab
        val now = now()
        // The tablet changed the theme earlier (loses) and the sort and folded groups later (win).
        // Ring on this device, and anything not shared, is never taken.
        tabletHas(key, mapOf(
            "s:theme" to setting(Store.THEME_DARK.toString(), now - 60_000),
            "s:sort" to setting(JSONObject.quote(Grouping.SORTS.last()), now + 60_000),
            "s:collapsedGroups" to setting("[\"Work\",\"Home\"]", now + 60_000),
            "s:ringHere" to setting("false", now + 60_000),
            "s:startTab" to setting(JSONObject.quote(Store.TAB_BACKLOG), now + 60_000),
        ))
        assertTrue(devices.sync())
        assertEquals(Store.THEME_LIGHT, store.theme)
        assertEquals(Store.PAUSE_CHOICES.last(), store.pauseSeconds)
        assertEquals(Grouping.SORTS.last(), store.sortFor(Store.TAB_CHECKINS))
        assertEquals(setOf("Work", "Home"), store.collapsed)
        assertTrue(store.ringHere)
        assertEquals("per device", startTab, store.startTab)
        // Taken in, not changed here: sent on with the tablet's time, not a new one.
        devices.sync()
        assertEquals(now + 60_000, JSONObject(phoneHas(key).getValue("s:sort")).getLong("at"))
        // Nothing new: nothing changes.
        assertFalse(devices.sync())
    }

    @Test
    fun aJoiningDeviceTakesTheOthersOrderAndSettings() {
        store.checkins = listOf(phone.daily("p", "Phone's own"), phone.daily("t", "Tablet's"))
        store.theme = Store.THEME_DARK // set before joining: not sent, the others' wins
        store.reorder(listOf("p", "t"))
        val key = tabletSetUp()
        tabletHas(key, mapOf(
            "o:list" to order(listOf("t", "p"), 5L),
            "s:theme" to setting(Store.THEME_LIGHT.toString(), 5L),
        ))
        joinTheTablets(key)
        assertTrue(devices.sync())
        assertEquals(listOf("t", "p"), store.checkins.map { it.id })
        assertEquals(Store.THEME_LIGHT, store.theme)
    }

    // ------------------------------------------------------------ photos, videos and clips

    private fun sha(b: ByteArray) = DeviceMedia.sha256(b)
    private fun media(files: Map<String, ByteArray>, at: Long) =
        JSONObject().put("files", JSONObject(files.mapValues { sha(it.value) } as Map<*, *>)).put("at", at).toString()

    /** The tablet puts [bytes] in the folder, as the devices share files. */
    private fun tabletUploads(key: ByteArray, bytes: ByteArray) {
        val blob = DeviceMedia.blobName(sha(bytes))
        f.write("from-$tab/$blob", LinkCrypto.seal(key, "${group()}/$blob", bytes))
    }

    @Test
    fun photosVideosAndClipsGoToOtherDevices() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        val photo = "photo bytes".toByteArray()
        val voice = "voice bytes".toByteArray()
        host.file("a", "photo-0.jpg").writeBytes(photo)
        host.file("a", "voice.m4a").writeBytes(voice)
        host.file("a", "video.tmp").writeBytes("half copied".toByteArray())
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        val m = JSONObject(phoneHas(key).getValue("m:a"))
        val files = m.getJSONObject("files")
        assertEquals(setOf("photo-0.jpg", "voice.m4a"), files.keys().asSequence().toSet())
        assertEquals(sha(photo), files.getString("photo-0.jpg"))
        // The files are in the folder once each, encrypted.
        for (b in listOf(photo, voice)) {
            val blob = DeviceMedia.blobName(sha(b))
            val sealed = f.read("from-${devices.side}/$blob")!!
            assertFalse(String(sealed, Charsets.ISO_8859_1).contains(String(b)))
            assertEquals(String(b), String(LinkCrypto.open(key, "${group()}/$blob", sealed)!!))
        }
        // Nothing changed: not stamped again or sent twice.
        val at = m.getLong("at")
        phone.clock.advance(1000)
        devices.sync()
        assertEquals(at, JSONObject(phoneHas(key).getValue("m:a")).getLong("at"))
    }

    @Test
    fun mediaFromAnotherDeviceWaitsForItsFiles() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        val video = ByteArray(200_000) { (it % 251).toByte() }
        val now = now()
        val file = File(host.media, "a/video.mp4")
        tabletHas(key, mapOf("m:a" to media(mapOf("video.mp4" to video), now + 1000)))
        devices.sync()
        assertFalse("not in the folder yet", file.exists())
        // A file that doesn't match its hash: not taken.
        val blob = DeviceMedia.blobName(sha(video))
        f.write("from-$tab/$blob", LinkCrypto.seal(key, "${group()}/$blob", "not it".toByteArray()))
        devices.sync()
        assertFalse(file.exists())
        // The real one arrives.
        tabletUploads(key, video)
        assertTrue(devices.sync())
        assertTrue(video.contentEquals(file.readBytes()))
        assertEquals("taken in, sent on with the tablet's time", now + 1000, JSONObject(phoneHas(key).getValue("m:a")).getLong("at"))
        // Removed on the tablet later: removed here.
        tabletHas(key, mapOf("m:a" to media(emptyMap(), now + 2000)))
        assertTrue(devices.sync())
        assertFalse(file.exists())
    }

    @Test
    fun theLaterMediaChangeWins() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        host.file("a", "photo-0.jpg").writeText("mine")
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        val at = JSONObject(phoneHas(key).getValue("m:a")).getLong("at")
        // Older on the tablet: ignored.
        val older = "older".toByteArray()
        tabletUploads(key, older)
        tabletHas(key, mapOf("m:a" to media(mapOf("photo-0.jpg" to older, "photo-1.jpg" to older), at - 1000)))
        devices.sync()
        assertEquals(listOf("mine"), host.photos("a"))
        // Changed here: stamped, and the new file goes up.
        phone.clock.advance(1000)
        val newer = "newer".toByteArray()
        host.file("a", "photo-0.jpg").writeBytes(newer)
        devices.sync()
        val m = JSONObject(phoneHas(key).getValue("m:a"))
        assertTrue(m.getLong("at") > at)
        assertEquals(sha(newer), m.getJSONObject("files").getString("photo-0.jpg"))
        assertNotNull(f.read("from-${devices.side}/${DeviceMedia.blobName(sha(newer))}"))
    }

    @Test
    fun filesNothingUsesAreCleanedUpOnceRead() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        val first = "first".toByteArray()
        host.file("a", "photo-0.jpg").writeBytes(first)
        devices.setUp(dir.path)
        tabletJoins()
        devices.sync()
        val oldBlob = "from-${devices.side}/${DeviceMedia.blobName(sha(first))}"
        assertNotNull(f.read(oldBlob))
        phone.clock.advance(1000)
        host.file("a", "photo-0.jpg").writeText("second")
        devices.sync()
        assertNotNull("the tablet hasn't read the change yet", f.read(oldBlob))
        val seq = devPrefs.getInt("sentSeq", 0)
        LinkProtocol.writeReceipts(f, tab, mapOf(devices.side to seq))
        devices.sync()
        assertNull(f.read(oldBlob))
        assertNotNull(f.read("from-${devices.side}/${DeviceMedia.blobName(sha("second".toByteArray()))}"))
    }

    @Test
    fun aCheckinDeletedElsewhereTakesItsMediaWithIt() {
        store.checkins = listOf(phone.daily("a", "Alpha"), phone.daily("b", "Beta"))
        host.file("a", "photo-0.jpg").writeText("photo")
        devices.setUp(dir.path)
        val key = tabletJoins()
        devices.sync()
        tabletHas(key, mapOf("d:a" to JSONObject().put("at", now() + 1000).toString()))
        assertTrue(devices.sync())
        assertTrue(host.photos("a").isEmpty())
        assertFalse(phoneHas(key).containsKey("m:a"))
    }

    // ------------------------------------------------------------ leaving and removing

    /** This phone's latest snapshot, opened with [key] (null if it can't be). */
    private fun snapshotWith(key: ByteArray): ByteArray? {
        val name = "from-${devices.side}/snapshot.gist"
        return LinkCrypto.open(key, "${group()}/$name", f.read(name)!!)
    }

    /** The new key sealed for [s] by [from], as [s] opens it: (generation, key, removed). */
    private fun rekeyFor(s: String, keys: Pair<String, String>, from: String): Triple<Int, ByteArray, Set<String>>? {
        val name = "from-$from/rekey-$s.gist"
        val sealed = f.read(name) ?: return null
        val h = LinkProtocol.hello(f, from)!!
        val o = JSONObject(String(LinkCrypto.open(LinkCrypto.sharedKey(keys.second, h.key, group()), "${group()}/$name", sealed)!!))
        val rm = o.getJSONArray("removed").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        return Triple(o.getInt("epoch"), Base64.getDecoder().decode(o.getString("key")), rm)
    }

    /** [from] seals a new key for this phone, generation 1, leaving out [removed]. */
    private fun rekeyFrom(from: String, keys: Pair<String, String>, key: ByteArray, removed: List<String>) {
        val phone = LinkProtocol.hello(f, devices.side)!!
        val name = "from-$from/rekey-${devices.side}.gist"
        val body = JSONObject().put("epoch", 1).put("key", Base64.getEncoder().encodeToString(key)).put("removed", JSONArray(removed))
        f.write(name, LinkCrypto.seal(LinkCrypto.sharedKey(keys.second, phone.key, group()), "${group()}/$name", body.toString().toByteArray()))
    }

    @Test
    fun leavingTakesThisDevicesFilesOutOfTheFolder() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        tabletJoins()
        devices.sync()
        val me = devices.side
        assertTrue(File(dir, "from-$me").exists())
        devices.leave()
        assertFalse(File(dir, "from-$me").exists())
        assertNull(devices.folder)
        assertFalse(store.tracking)
        assertEquals("your data stays", listOf("a"), store.checkins.map { it.id })
    }

    @Test
    fun aDeviceThatLeftIsNoLongerListedOrWaitedFor() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        assertEquals(listOf(tab), devices.others().map { it.first })
        // The tablet left: its files are gone from the folder (an empty folder may linger).
        File(dir, "from-$tab").listFiles()!!.forEach { it.delete() }
        assertTrue(devices.others().isEmpty())
        store.updateCheckin("a") { it.copy(name = "Alpha 2") }
        devices.sync()
        assertTrue("still syncing", JSONObject(phoneHas(key).getValue("c:a")).toString().contains("Alpha 2"))
    }

    @Test
    fun removingADeviceSwitchesTheOthersToANewKey() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val old = tabletJoins()
        val lostKeys = LinkCrypto.newKeyPair()
        assertTrue(old.contentEquals(deviceJoins("lost", lostKeys)))
        assertEquals(setOf(tab, "lost"), devices.others().map { it.first }.toSet())

        devices.remove("lost")
        assertFalse("its files leave the folder", File(dir, "from-lost").exists())
        assertEquals(listOf(tab), devices.others().map { it.first })
        val (gen, key, removed) = rekeyFor(tab, tabKeys, devices.side)!!
        assertEquals(1, gen)
        assertFalse(key.contentEquals(old))
        assertEquals(setOf("lost"), removed)
        assertNull("none for the removed one", f.read("from-${devices.side}/rekey-lost.gist"))

        // Everything is published again with the new key; the old one can't read it.
        devices.sync()
        assertTrue(phoneHas(key).containsKey("c:a"))
        assertNull(snapshotWith(old))

        // It comes back (its copy of the folder syncs again): still not listed, let in or read.
        val inv = devices.invitation()!!.first
        val now = now()
        LinkProtocol.writeHello(f, LinkHello("lost", "lost", lostKeys.first, LinkInvites.proof(inv.token, group(), "lost", lostKeys.first, now), now))
        LinkProtocol.publish(f, group(), "lost", old, 1, mapOf("c:z" to json(phone.daily("z", "Sneaky"))), emptyList(),
            mapOf("c:z" to json(phone.daily("z", "Sneaky"))))
        devices.sync()
        assertEquals(listOf(tab), devices.others().map { it.first })
        assertNull(f.read("from-${devices.side}/key-lost.gist"))
        assertNull(store.checkins.firstOrNull { it.id == "z" })
    }

    @Test
    fun aNewKeyFromAnotherDeviceIsTaken() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val old = tabletJoins()
        deviceJoins("lost", LinkCrypto.newKeyPair())
        devices.sync()
        // The tablet removes "lost": a new key for this phone, and its own items with it.
        val key = ByteArray(32) { 9 }
        rekeyFrom(tab, tabKeys, key, listOf("lost"))
        tabletHas(key, mapOf("c:t" to json(phone.daily("t", "From the tablet").copy(updatedAt = 5))))
        assertTrue(devices.sync())
        assertEquals("From the tablet", store.checkins.first { it.id == "t" }.name)
        assertEquals(listOf(tab), devices.others().map { it.first })
        assertEquals(1, devPrefs.getInt("epoch", 0))
        assertTrue("published again with it", phoneHas(key).containsKey("c:a"))
        assertNull(snapshotWith(old))
    }

    @Test
    fun twoDevicesRemovingAtOnceEndWithAKeyWithoutEither() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        tabletJoins()
        deviceJoins("lostone", LinkCrypto.newKeyPair())
        deviceJoins("losttwo", LinkCrypto.newKeyPair())
        // The tablet removes one (and seals its key for this phone); this phone removes the other.
        rekeyFrom(tab, tabKeys, ByteArray(32) { 3 }, listOf("losttwo"))
        devices.remove("lostone")
        devices.sync()
        // Whichever key won, the one in use now leaves both out: the tablet gets it.
        val (gen, _, removed) = rekeyFor(tab, tabKeys, devices.side)!!
        assertEquals(2, gen)
        assertEquals(setOf("lostone", "losttwo"), removed)
        assertEquals(2, devPrefs.getInt("epoch", 0))
        assertEquals(listOf(tab), devices.others().map { it.first })
    }

    // ------------------------------------------------------------ invites and tidying the folder

    @Test
    fun devicesLetInOnlyTheOneWithTheirInvite() {
        devices.setUp(dir.path)
        val group = group()
        val (inv, _) = devices.invitation()!!
        assertEquals('d', inv.kind)
        // A device without the invite gets no key.
        LinkProtocol.writeHello(f, LinkHello("eve", "Eve", LinkCrypto.newKeyPair().first))
        devices.sync()
        assertNull(f.read("from-${devices.side}/key-eve.gist"))
        // The tablet with it does; then it's used up.
        fun hello(side: String) = LinkCrypto.newKeyPair().first.let { pub ->
            LinkHello(side, side, pub, LinkInvites.proof(inv.token, group, side, pub, now()), now())
        }
        LinkProtocol.writeHello(f, hello("tab"))
        devices.sync()
        assertNotNull(f.read("from-${devices.side}/key-tab.gist"))
        LinkProtocol.writeHello(f, hello("tab2"))
        devices.sync()
        assertNull("used once", f.read("from-${devices.side}/key-tab2.gist"))
        assertFalse("a new invite next time", devices.invitation()!!.first.token.contentEquals(inv.token))
    }

    @Test
    fun aJoiningDeviceTakesTheKeyOnlyFromItsInviter() {
        val group = "g1"
        f.write(Devices.MARKER, JSONObject().put("format", Devices.FORMAT).put("group", group).toString().toByteArray())
        val tablet = LinkCrypto.newKeyPair()
        val eve = LinkCrypto.newKeyPair()
        LinkProtocol.writeHello(f, LinkHello("tab", "Tablet", tablet.first))
        LinkProtocol.writeHello(f, LinkHello("eve", "Eve", eve.first))
        val inv = LinkInvite('d', LinkInvites.fingerprint(tablet.first), LinkInvites.newToken())
        assertNull(devices.join(dir.path, inv))
        val phone = LinkProtocol.hello(f, devices.side)!!
        assertTrue(LinkInvites.proves(phone, inv.token, group, Long.MAX_VALUE))
        // Eve offers a key of her own: ignored.
        val eveName = "from-eve/key-${devices.side}.gist"
        f.write(eveName, LinkCrypto.seal(LinkCrypto.sharedKey(eve.second, phone.key, group), "$group/$eveName", ByteArray(32) { 7 }))
        devices.sync()
        assertFalse(devices.ready)
        // The tablet's: taken.
        val name = "from-tab/key-${devices.side}.gist"
        f.write(name, LinkCrypto.seal(LinkCrypto.sharedKey(tablet.second, phone.key, group), "$group/$name", ByteArray(32) { 1 }))
        devices.sync()
        assertTrue(devices.ready)
        // An invite that isn't from anyone there.
        devices.leave()
        assertEquals(Devices.JoinProblem.NOT_THEIR_INVITE,
            devices.join(dir.path, LinkInvite('d', LinkInvites.fingerprint(LinkCrypto.newKeyPair().first), inv.token)))
    }

    @Test
    fun aDeviceOnItsOwnKeepsJustItsSnapshot() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        devices.sync()
        store.updateCheckin("a") { it.copy(name = "Alpha 2") }
        devices.sync()
        val mine = f.names("from-${devices.side}")
        assertTrue(mine.none { Regex("\\d{6}\\.gist").matches(it) })
        assertTrue("snapshot.gist" in mine)
    }

    @Test
    fun aKeyIsRemovedOnceTheOtherDeviceHasIt() {
        store.checkins = listOf(phone.daily("a", "Alpha"))
        devices.setUp(dir.path)
        val key = tabletJoins()
        val name = "from-${devices.side}/key-$tab.gist"
        devices.sync()
        assertNotNull("not picked up yet", f.read(name))
        // The tablet publishes with the key: it has it.
        tabletHas(key, mapOf("c:t" to json(phone.daily("t", "Tablet's"))))
        devices.sync()
        assertNull(f.read(name))
    }
}

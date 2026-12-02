package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Confirming before connecting, on the JVM: the preview opens only with its code, and a "Not
 * this one" withdraws the code on the side that showed it, from the page or any sync. The
 * emulator's ConnectionsWizardTest has the pages.
 */
class HandshakeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val phone = LinkPhone()
    private val links get() = phone.links
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = tmp.newFolder("Gist")
    }

    @Test
    fun aPreviewOnlyOpensWithItsCode() {
        val token = LinkInvites.newToken()
        val p = ConnectPreview(name = "Alex", device = "Pixel", sample = listOf("Morning pills"), count = 2)
        assertEquals(p, Handshake.open(token, Handshake.seal(token, p)))
        assertNull(Handshake.open(LinkInvites.newToken(), Handshake.seal(token, p)))
    }

    @Test
    fun theSideThatShowedAManualCodeWithdrawsItOnANo() {
        val l = links.invite(File(dir, "People/Jess").apply { mkdirs() }.path)
        val inv = links.invitation(l)!!.first
        Handshake.decline(FileFolder(File(dir, "People/Jess")), inv.token)
        assertEquals(listOf("Jess"), links.withdrawDeclined())
        assertTrue("withdrawn", links.all.isEmpty())
    }

    @Test
    fun anySyncWithdrawsATurnedDownCodeFirst() {
        val jess = File(dir, "People/Jess").apply { mkdirs() }
        val l = links.invite(jess.path)
        val inv = links.invitation(l)!!.first
        Handshake.putPreview(FileFolder(jess), inv.token, ConnectPreview(name = "Alex"))
        links.sync()
        assertEquals("no answer yet: still open", 1, links.all.size)
        Handshake.decline(FileFolder(jess), inv.token)
        links.sync()
        assertTrue("withdrawn by the sync", links.all.isEmpty())
        assertTrue("preview and answer gone", FileFolder(jess).read(Handshake.PREVIEW) == null && FileFolder(jess).read(Handshake.DECLINED) == null)
        // Your devices too: the open invite is withdrawn.
        val devices = phone.devices
        devices.setUp(File(dir, "My devices").apply { mkdirs() }.path)
        val dinv = devices.invitation()!!.first
        Handshake.decline(FileFolder(File(dir, "My devices")), dinv.token)
        devices.sync()
        assertNull("withdrawn by the sync", phone.devices.openInvitation())
    }
}

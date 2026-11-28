package dev.gist.checkin

import org.junit.Assert.assertEquals
import org.junit.Test

/** A profile's folder code ("Personal - crti") is the iPhone's too (ManualConfirmTests there). */
class GistFolderCodeTest {
    @Test
    fun theCodeIsTheSameOnBothPhones() {
        assertEquals("crtiymu3cvsid5ue", GistFolder.code("", 16))
        assertEquals("99vb6rzwyv7rb3zm", GistFolder.code("a1b2c3d4e5f6a7b8", 16))
    }

    @Test
    fun namesAreMadeSafeTheSameWay() {
        assertEquals("Work mine", GistFolder.safeName("Work: mine"))
    }
}

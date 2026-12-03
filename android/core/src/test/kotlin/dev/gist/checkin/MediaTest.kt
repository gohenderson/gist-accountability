package dev.gist.checkin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A profile's media and picture on the JVM: where photos, a video and a voice clip are kept,
 * in order, what's kept when the background changes, and the picture's rules (the later change
 * wins, what a picture from elsewhere may be, the letter and color without one). The emulator
 * decodes, crops and shows them.
 */
class MediaTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun photosVideoAndClipAreKeptPerCheckinInOrder() {
        val media = MediaFolder(tmp.newFolder("backgrounds"))
        for (i in listOf(10, 2, 0)) media.putPhoto("c", i, "p$i".toByteArray())
        File(media.dir("c"), "photo-x.jpg").writeText("not one")
        assertEquals(listOf("photo-0.jpg", "photo-2.jpg", "photo-10.jpg"), media.photoFiles("c").map { it.name })
        assertEquals(listOf("p0", "p2", "p10"), media.photos("c").map { String(it) })
        assertNull(media.video("c"))
        media.putVideo("c", "v".toByteArray())
        assertTrue(media.hasVideo("c"))
        assertFalse("an empty clip isn't one", media.voiceFile("c").also { it.writeBytes(ByteArray(0)) }.let { media.hasVoice("c") })
        media.putVoice("c", "clip".toByteArray())
        assertArrayEquals("clip".toByteArray(), media.voice("c"))
        assertTrue(media.ready("c", Background(kind = Background.SLIDESHOW)))
        assertTrue(media.ready("c", Background(kind = Background.VIDEO)))
        assertFalse(media.ready("other", Background(kind = Background.PHOTO)))
        assertEquals(File(media.root, "c/video.mp4"), media.videoFile("c"))
    }

    @Test
    fun switchingTheBackgroundKeepsOnlyWhatItShows() {
        val media = MediaFolder(tmp.newFolder("backgrounds"))
        media.putPhoto("c", 0, "p".toByteArray())
        media.putVideo("c", "v".toByteArray())
        media.putVoice("c", "clip".toByteArray())
        media.keepOnly("c", Background(kind = Background.PHOTO))
        assertTrue(media.hasPhotos("c"))
        assertFalse(media.hasVideo("c"))
        assertTrue("the clip stays", media.hasVoice("c"))
        media.putVideo("c", "v".toByteArray())
        media.keepOnly("c", Background(kind = Background.VIDEO))
        assertFalse(media.hasPhotos("c"))
        assertTrue(media.hasVideo("c"))
        media.keepOnly("c", Background())
        assertFalse(media.hasVideo("c"))
        media.putPhoto("d", 0, "p".toByteArray())
        media.delete("c")
        assertFalse(File(media.root, "c").exists())
        assertTrue(media.hasPhotos("d"))
        media.deleteAll()
        assertFalse(media.root.exists())
    }

    @Test
    fun theLaterPictureChangeWins() {
        val db = GistDb(JdbcSql.open())
        val dir = tmp.newFolder("files")
        assertEquals("never", 0L, ProfilePictures.changedAt(db, "", dir))
        ProfilePictures.file(dir).writeText("png")
        ProfilePictures.file(dir).setLastModified(5_000)
        assertEquals("set before pictures were shared: the file's time", 5_000L, ProfilePictures.changedAt(db, "", dir))
        ProfilePictures.stamp(db, "", 9_000)
        assertEquals(9_000L, ProfilePictures.changedAt(db, "", dir))
        assertEquals("each profile its own", 0L, ProfilePictures.changedAt(db, "work", tmp.newFolder("work")))
        assertTrue(ProfilePictures.takes(9_001, 9_000))
        assertFalse(ProfilePictures.takes(9_000, 9_000))
        // The JPEG copy is made again when the picture is newer.
        assertTrue(ProfilePictures.jpegStale(dir))
        ProfilePictures.jpegFile(dir).writeText("jpg")
        ProfilePictures.jpegFile(dir).setLastModified(6_000)
        assertFalse(ProfilePictures.jpegStale(dir))
        ProfilePictures.file(dir).setLastModified(7_000)
        assertTrue(ProfilePictures.jpegStale(dir))
    }

    @Test
    fun aPictureFromElsewhereMustBeSmall() {
        assertTrue(ProfilePictures.smallEnough(1000, 256, 256))
        assertFalse(ProfilePictures.smallEnough(ProfilePictures.MAX_BYTES + 1, 256, 256))
        assertFalse(ProfilePictures.smallEnough(1000, ProfilePictures.MAX_SIDE + 1, 10))
        assertFalse("not an image", ProfilePictures.smallEnough(1000, 0, 0))
    }

    @Test
    fun withoutAPictureALetterOnASteadyColor() {
        assertEquals("W", ProfilePictures.initial("work"))
        assertEquals("2", ProfilePictures.initial("  2nd phone"))
        assertEquals("S", ProfilePictures.initial("(side)"))
        assertEquals("?", ProfilePictures.initial(""))
        assertEquals("😀", ProfilePictures.initial("😀"))
        assertEquals(ProfilePictures.colorIndex("work"), ProfilePictures.colorIndex("work"))
        assertEquals("the first profile", ProfilePictures.colorIndex("default"), ProfilePictures.colorIndex(""))
        assertTrue((0 until 50).map { ProfilePictures.colorIndex("p$it") }.all { it in ProfilePictures.PALETTE.indices })
        // As the iPhone works it out (Java's String.hashCode), so a profile's color matches.
        assertEquals(Math.floorMod("work".hashCode(), 7), ProfilePictures.colorIndex("work"))
    }
}

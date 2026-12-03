package dev.gist.checkin

import java.io.File

/**
 * A profile's media: the photos and video shown while a check-in rings ([Background]) and a
 * voice check-in's clip, a folder per check-in under [root]:
 * `<checkinId>/photo-0.jpg, photo-1.jpg, …`, `video.mp4` and `voice.m4a`. On Android the root
 * is the profile's files/backgrounds ([Backgrounds], which also picks, shrinks and checks
 * media); backups and your devices read and write it through [MediaFiles].
 */
class MediaFolder(val root: File) : MediaFiles {
    fun dir(checkinId: String): File = File(root, checkinId).apply { mkdirs() }

    fun photoFile(checkinId: String, index: Int): File = File(dir(checkinId), "photo-$index.jpg")
    fun videoFile(checkinId: String): File = File(dir(checkinId), "video.mp4")
    fun voiceFile(checkinId: String): File = File(dir(checkinId), "voice.m4a")

    /** The check-in's photos, in order (photo-2 before photo-10). */
    fun photoFiles(checkinId: String): List<File> =
        (File(root, checkinId).listFiles() ?: emptyArray())
            .mapNotNull { f -> PHOTO.matchEntire(f.name)?.let { it.groupValues[1].toInt() to f } }
            .sortedBy { it.first }
            .map { it.second }

    fun hasVoice(checkinId: String): Boolean = File(File(root, checkinId), "voice.m4a").let { it.exists() && it.length() > 0 }

    fun clearPhotos(checkinId: String) = photoFiles(checkinId).forEach { it.delete() }
    fun clearVideo(checkinId: String) { File(File(root, checkinId), "video.mp4").delete() }

    /** Removes media that [bg] doesn't use (the video after switching to photos, say). The voice clip stays. */
    fun keepOnly(checkinId: String, bg: Background) {
        if (bg.kind != Background.PHOTO && bg.kind != Background.SLIDESHOW) clearPhotos(checkinId)
        if (bg.kind != Background.VIDEO) clearVideo(checkinId)
    }

    /** Every check-in's media. */
    fun deleteAll() { root.deleteRecursively() }

    // MediaFiles: whole files, for backups and your devices.
    override fun photos(checkinId: String): List<ByteArray> = photoFiles(checkinId).map { it.readBytes() }
    override fun video(checkinId: String): ByteArray? = File(File(root, checkinId), "video.mp4").takeIf { it.exists() }?.readBytes()
    override fun voice(checkinId: String): ByteArray? = if (hasVoice(checkinId)) voiceFile(checkinId).readBytes() else null
    override fun hasPhotos(checkinId: String): Boolean = photoFiles(checkinId).isNotEmpty()
    override fun hasVideo(checkinId: String): Boolean = File(File(root, checkinId), "video.mp4").exists()
    override fun putPhoto(checkinId: String, index: Int, bytes: ByteArray) = photoFile(checkinId, index).writeBytes(bytes)
    override fun putVideo(checkinId: String, bytes: ByteArray) = videoFile(checkinId).writeBytes(bytes)
    override fun putVoice(checkinId: String, bytes: ByteArray) = voiceFile(checkinId).writeBytes(bytes)
    override fun delete(checkinId: String) { File(root, checkinId).deleteRecursively() }

    companion object {
        const val MAX_PHOTOS = Background.MAX_PHOTOS
        const val MAX_VIDEO_BYTES = 30L * 1024 * 1024
        const val MAX_CLIP_BYTES = 10L * 1024 * 1024
        private val PHOTO = Regex("photo-(\\d+)\\.jpg")
    }
}

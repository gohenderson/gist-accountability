package dev.gist.checkin

import android.content.Context

/**
 * Backups ([Backup], in the core) for the profile [context] works in: its check-ins, comments,
 * media files ([Backgrounds]) and alarms ([AlarmScheduler]).
 */
fun Backup(context: Context): Backup = Backup(Store(context), Comments(context), BackgroundFiles(context), PhoneAlarms(context))

/** A check-in's photos, video and voice clip: [Backgrounds]' files, for the core. */
class BackgroundFiles(private val context: Context) : MediaFiles {
    override fun photos(checkinId: String): List<ByteArray> = Backgrounds.photos(context, checkinId).map { it.readBytes() }
    override fun video(checkinId: String): ByteArray? = Backgrounds.videoFile(context, checkinId).takeIf { it.exists() }?.readBytes()
    override fun voice(checkinId: String): ByteArray? =
        if (Backgrounds.hasVoice(context, checkinId)) Backgrounds.voiceFile(context, checkinId).readBytes() else null
    override fun hasPhotos(checkinId: String): Boolean = Backgrounds.photos(context, checkinId).isNotEmpty()
    override fun hasVideo(checkinId: String): Boolean = Backgrounds.hasVideo(context, checkinId)
    override fun putPhoto(checkinId: String, index: Int, bytes: ByteArray) = Backgrounds.photoFile(context, checkinId, index).writeBytes(bytes)
    override fun putVideo(checkinId: String, bytes: ByteArray) = Backgrounds.videoFile(context, checkinId).writeBytes(bytes)
    override fun putVoice(checkinId: String, bytes: ByteArray) = Backgrounds.voiceFile(context, checkinId).writeBytes(bytes)
    override fun delete(checkinId: String) = Backgrounds.delete(context, checkinId)
}

/** The phone's alarms ([AlarmScheduler]), for the core. */
class PhoneAlarms(private val context: Context) : Alarms {
    override fun schedule(c: Checkin) = AlarmScheduler.schedule(context, c)
    override fun cancel(checkinId: String) = AlarmScheduler.cancel(context, checkinId)
}

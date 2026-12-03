package dev.gist.checkin

import android.content.Context

/**
 * Backups ([Backup], in the core) for the profile [context] works in: its check-ins, comments,
 * media files ([Backgrounds]) and alarms ([AlarmScheduler]).
 */
fun Backup(context: Context): Backup = Backup(Store(context), Comments(context), BackgroundFiles(context), PhoneAlarms(context))

/** A check-in's photos, video and voice clip: [context]'s profile's [MediaFolder], for the core. */
fun BackgroundFiles(context: Context): MediaFiles = Backgrounds.folder(context)

/** The phone's alarms ([AlarmScheduler]), for the core. */
class PhoneAlarms(private val context: Context) : Alarms {
    override fun schedule(c: Checkin) = AlarmScheduler.schedule(context, c)
    override fun cancel(checkinId: String) = AlarmScheduler.cancel(context, checkinId)
}

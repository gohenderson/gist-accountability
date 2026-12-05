package dev.gist.checkin

import java.io.File

/**
 * What connections and your devices need from the phone, beyond the database: its alarms,
 * telling you about new comments and answers, the profile picture, the check-ins' media files,
 * and this device's name and model. On Android, `PhoneHost(context)`.
 */
interface Host {
    val alarms: Alarms

    /** New comments from someone else on one thing arrived: tell the user (a notification effect, [Effects.run]). */
    fun showComments(news: List<Comment>)

    /** Your profile's picture as you share it (a JPEG), or null. */
    fun sharedPicture(): ByteArray?

    /** When your profile's picture last changed (ms; 0 if never). */
    fun pictureChangedAt(): Long

    /** Takes the profile's picture from another of your devices, changed at [at] ([jpeg] null: removed), if that's the later change. True if taken. */
    fun takePicture(jpeg: ByteArray?, at: Long): Boolean

    /** This device's name (what your comments are signed with when you haven't given your own). */
    fun deviceName(): String

    /** The phone's model: this device's name until you give it one. */
    fun model(): String

    /** The profile's media: a folder per check-in, its photos, video and voice clip. */
    fun mediaDir(): File

    /** Answered on another of your devices (already off the waiting list): stop ringing for them here. */
    fun answeredElsewhere(done: List<Pending>)

    /** This device left your devices' group [group] (started over elsewhere): stop its automatic connection. */
    fun leftDevices(group: String)
}

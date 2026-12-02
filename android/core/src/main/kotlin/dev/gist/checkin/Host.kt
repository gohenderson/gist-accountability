package dev.gist.checkin

/**
 * What connections (and, next, your devices) need from the phone, beyond the database: its
 * alarms, telling you about new comments, the profile picture you share, and this device's
 * name. On Android, `PhoneHost(context)`.
 */
interface Host {
    val alarms: Alarms

    /** New comments from someone else arrived: tell the user. */
    fun showComments(news: List<Comment>)

    /** Your profile's picture as you share it (a JPEG), or null. */
    fun sharedPicture(): ByteArray?

    /** This device's name (what your comments are signed with when you haven't given your own). */
    fun deviceName(): String
}

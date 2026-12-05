package dev.gist.checkin

import android.content.Context
import android.graphics.Bitmap

/**
 * Connections ([Connections], in the core) for the profile [context] works in, opening folders
 * by path or through the folder picker ([LinkFolder.open]).
 */
fun Connections(context: Context, openFolder: (String) -> LinkFolder = { LinkFolder.open(context, it) }): Connections =
    Connections(Db.get(context).core, Profiles.of(context), openFolder, PhoneHost(context))

/**
 * The phone, for the core: alarms, notifications, your profile's picture, the check-ins'
 * media, this device's name and model, and automatic connections.
 */
class PhoneHost(private val context: Context) : Host {
    override val alarms: Alarms = PhoneAlarms(context)
    override fun showComments(news: List<Comment>) = Notif.showComments(context, news)
    override fun sharedPicture(): ByteArray? = ProfilePicture.shared(context)
    override fun pictureChangedAt(): Long = ProfilePicture.changedAt(context, Profiles.of(context))
    override fun takePicture(jpeg: ByteArray?, at: Long): Boolean = ProfilePicture.take(context, jpeg, at)
    override fun deviceName(): String = Devices(context).name
    override fun model(): String = android.os.Build.MODEL.orEmpty()
    override fun mediaDir(): java.io.File = Backgrounds.root(context)
    override fun answeredElsewhere(done: List<Pending>) = SoftAlarm.closedElsewhere(context, done)
    override fun leftDevices(group: String) {
        val auto = EasyConnect.folderId(group)
        if (EasyConnect.isAuto(context, auto)) EasyConnect.unshareAfterSending(context, auto)
    }
}

/**
 * Carries out the effects waiting in every profile (Effects: notifications so far), off the main
 * thread: at start and when Gist comes to the front, in case the app ended before doing them.
 */
object PhoneEffects {
    fun runAll(context: Context) {
        val app = context.applicationContext
        Thread {
            for (p in Profiles.contexts(app)) {
                runCatching { Effects.run(Db.get(p).core, Profiles.of(p), PhoneHost(p)) }
            }
        }.start()
    }
}

/** The picture [l]'s person shares (their profile's), or null; decoded once per picture. */
fun Connections.picture(l: Link): Bitmap? {
    val jpeg = pictureJpeg(l) ?: return null
    val key = "${l.id}:${jpeg.size}:${jpeg.contentHashCode()}"
    synchronized(pictures) {
        pictures[key]?.let { return it }
        return ProfilePicture.decode(jpeg)?.also { b ->
            pictures.keys.removeAll { it.startsWith("${l.id}:") }
            pictures[key] = b
        }
    }
}

private val pictures = HashMap<String, Bitmap>()

/** Runs [Connections.sync] now, on this thread (the background service). True when what's shared with you changed. */
fun Connections.Companion.syncNow(context: Context): Boolean {
    val links = Connections(context)
    if (links.here.isEmpty()) return false
    return try { synchronized(SYNC) { links.sync() } } catch (e: Exception) { false }
}

/** Runs [Connections.sync] off the main thread, then [then] on it when what's shared with you changed. */
fun Connections.Companion.syncInBackground(activity: android.app.Activity, then: () -> Unit = {}) {
    val links = Connections(Profiles.scoped(activity, Profiles.of(activity)))
    if (links.here.isEmpty()) return
    Thread {
        // A folder it can't reach (deleted, access gone) mustn't take the app down.
        val changed = try { synchronized(SYNC) { links.sync() } } catch (e: Exception) { false }
        if (changed) activity.runOnUiThread { if (!activity.isFinishing) then() }
    }.start()
}

/**
 * The side that showed manual codes: withdraws any someone turned down (their "no" has
 * arrived in its folder). Who each was for (a person's folder name, or "your device").
 * Every sync does this first too ([Connections.sync], [Devices.sync]), so a turned-down code
 * can't be used once its "no" has arrived, whether or not this page is open.
 */
fun Handshake.withdrawDeclined(context: Context): List<String> =
    Connections(context).withdrawDeclined() + (if (Devices(context).withdrawDeclined()) listOf("your device") else emptyList())

/** What this side shows with a code: [kind] 'd' your devices (with a sample), 'c' a person. */
fun ConnectPreview.Companion.of(context: Context, kind: Char): ConnectPreview =
    ConnectPreview.of(Connections(context).myName, Devices(context).name.trim().ifEmpty { android.os.Build.MODEL },
        Store(context).checkins, kind)

package dev.gist.checkin

import android.app.Activity
import android.content.Context

/**
 * Your devices ([Devices], in the core) for the profile [context] works in, opening folders
 * by path or through the folder picker ([LinkFolder.open]).
 */
fun Devices(context: Context, openFolder: (String) -> LinkFolder = { LinkFolder.open(context, it) }): Devices =
    Devices(Db.get(context).core, Profiles.of(context), openFolder, PhoneHost(context))

/** Syncs your devices now, on this thread (the background service). True when anything changed. */
fun Devices.Companion.syncNow(context: Context): Boolean {
    val devices = Devices(context)
    if (devices.folder == null) return false
    // A folder it can't reach (deleted, access gone): nothing to do yet.
    return try { synchronized(SYNC) { devices.sync() } } catch (e: Exception) { false }
}

/** Syncs your devices off the main thread; then [then] on it when anything here changed. */
fun Devices.Companion.syncInBackground(activity: Activity, then: () -> Unit = {}) {
    val devices = Devices(Profiles.scoped(activity, Profiles.of(activity)))
    if (devices.folder == null) return
    Thread {
        val changed = try { synchronized(SYNC) { devices.sync() } } catch (e: Exception) { false }
        if (changed) activity.runOnUiThread { if (!activity.isFinishing) then() }
    }.start()
}

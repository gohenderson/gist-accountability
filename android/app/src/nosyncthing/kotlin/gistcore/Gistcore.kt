package gistcore

/**
 * A stand-in for Gist's Go core, compiled only into builds without android/syncthing/gistsync.aar
 * (the Go core is built into the same library as Syncthing, from shared/core/gistcore): the same
 * calls as gomobile's Java for it. The app doesn't use it: GoCoreOnPhone sees this build has no
 * Go and leaves every piece to the Kotlin core.
 */
@Suppress("UNUSED_PARAMETER", "unused")
object Gistcore {
    private fun missing(): Nothing = throw UnsupportedOperationException("This build doesn't include the Go core")

    @JvmStatic fun version(): String = ""
    @JvmStatic fun dayForAlarm(date: String, hour: Long, aboutYesterday: Boolean): String = missing()
    @JvmStatic fun lastDays(n: Long, today: String): String = missing()
}

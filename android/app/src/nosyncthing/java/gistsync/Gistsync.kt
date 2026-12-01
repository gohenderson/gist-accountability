package gistsync

/**
 * A stand-in for Gist's Syncthing bridge, compiled only into builds without it (no
 * android/syncthing/gistsync.aar, which CI builds from shared/syncthing): it has the same calls
 * as the real one (gomobile's Java for shared/syncthing/gistsync), and says Syncthing isn't here.
 * SyncthingEngine sees an empty [version] and doesn't offer automatic connections.
 */
@Suppress("UNUSED_PARAMETER", "unused")
object Gistsync {
    private fun missing(): Nothing = throw UnsupportedOperationException("This build doesn't include Syncthing")

    @JvmStatic fun version(): String = ""
    @JvmStatic fun running(): Boolean = false
    @JvmStatic fun home(): String = ""
    @JvmStatic fun deviceID(): String = ""
    @JvmStatic fun start(home: String, tmp: String): Unit = missing()
    @JvmStatic fun stop() {}
    @JvmStatic fun status(): String = missing()
    @JvmStatic fun recentLog(lines: Long): String = ""
    @JvmStatic fun setOptions(changes: String): Unit = missing()
    @JvmStatic fun setName(name: String): Unit = missing()
    @JvmStatic fun devices(): String = missing()
    @JvmStatic fun addDevice(id: String, name: String, addresses: String): Unit = missing()
    @JvmStatic fun removeDevice(id: String): Unit = missing()
    @JvmStatic fun folders(): String = missing()
    @JvmStatic fun shareFolder(id: String, label: String, path: String, devices: String): Unit = missing()
    @JvmStatic fun setFolderPath(id: String, path: String): Unit = missing()
    @JvmStatic fun removeFolder(id: String): Unit = missing()
    @JvmStatic fun pendingDevices(): String = missing()
    @JvmStatic fun pendingFolders(): String = missing()
    @JvmStatic fun connected(): String = missing()
    @JvmStatic fun completion(folder: String, device: String): String = missing()
    @JvmStatic fun scan(id: String): Unit = missing()
}

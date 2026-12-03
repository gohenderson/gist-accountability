package dev.gist.checkin

import android.content.Context
import gistsync.Gistsync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File


/**
 * Syncthing inside Gist, for automatic connections.
 *
 * Syncthing is linked into the app as a library with Gist's bridge (`gistsync`, in
 * shared/syncthing; built by CI, .github/scripts/build-syncthing.sh, into libgojni.so) and runs
 * in Gist's own process, as on the iPhone. Gist calls the bridge's functions directly:
 * Syncthing's web GUI and REST API are off, so nothing listens on the phone for Gist to talk to.
 * It keeps its keys, settings and database in [home] (files/syncthing). Which folders it shares,
 * with which devices, is up to [EasyConnect].
 *
 * There's one Syncthing per process: [start] fails while another [home] is running.
 */
class SyncthingEngine(
    context: Context,
    /** Its own folder: keys, settings, database. */
    val home: File = File(context.applicationContext.filesDir, "syncthing"),
) : Syncthing {
    private val app = context.applicationContext

    /** The library Syncthing is in (its size, for Settings). */
    val library = File(app.applicationInfo.nativeLibraryDir, "libgojni.so")

    /**
     * Whether this build has Syncthing: its library is installed (it's unpacked on install).
     * Checked without loading it, so Syncthing's code stays out of memory until it's started.
     */
    override val available: Boolean get() = library.isFile

    /** Whether Syncthing runs here, for this [home]. */
    override val running: Boolean
        get() = loaded && Gistsync.running() && Gistsync.home() == home.canonicalFile.path

    /**
     * Whether Android lets Gist use the network at all. Some phones (GrapheneOS's Network
     * permission, firewall settings) can turn it off for an app: then every socket fails with
     * EPERM, Syncthing's included.
     */
    fun networkAllowed(): Boolean = try {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).close()
        true
    } catch (e: java.net.SocketException) {
        !(e.message ?: "").contains("EPERM")
    } catch (e: SecurityException) {
        false
    }

    @Synchronized
    override fun start() {
        if (running) return
        check(available) { "This build doesn't include Syncthing" }
        home.mkdirs()
        loaded = true
        Gistsync.start(home.canonicalFile.path, app.cacheDir.path)
    }

    @Synchronized
    override fun stop() {
        if (running) Gistsync.stop()
    }

    override fun deviceId(): String = Gistsync.deviceID().ifEmpty { throw IllegalStateException("Syncthing isn't running") }

    override fun version(): String = Gistsync.version().also { loaded = true }

    /** Syncthing's memory and uptime: sys, alloc (bytes), goroutines, uptime (seconds). */
    fun status(): JSONObject = JSONObject(Gistsync.status())

    override fun setOptions(changes: JSONObject) = Gistsync.setOptions(changes.toString())

    override fun setName(name: String) = Gistsync.setName(name)

    override fun devices(): Map<String, String> = strings(JSONObject(Gistsync.devices()))

    override fun addDevice(id: String, name: String, addresses: List<String>) =
        Gistsync.addDevice(id, name, JSONArray(addresses).toString())

    override fun removeDevice(id: String) = Gistsync.removeDevice(id)

    override fun shareFolder(id: String, label: String, path: String, devices: List<String>) =
        Gistsync.shareFolder(id, label, path, JSONArray(devices).toString())

    override fun removeFolder(id: String) = Gistsync.removeFolder(id)

    override fun folderDevices(): Map<String, List<String>> = JSONObject(Gistsync.folders()).let { o ->
        o.keys().asSequence().associateWith { list(o.getJSONObject(it).optJSONArray("devices")) }
    }

    override fun pendingDevices(): Map<String, String> = strings(JSONObject(Gistsync.pendingDevices()))

    override fun pendingFolders(): Map<String, List<String>> = JSONObject(Gistsync.pendingFolders()).let { o ->
        o.keys().asSequence().associateWith { list(o.optJSONArray(it)) }
    }

    override fun connected(): Set<String> = list(JSONArray(Gistsync.connected())).toSet()

    override fun completion(folder: String, device: String): Double = Gistsync.completion(folder, device).toDouble()

    override fun scan(id: String) = Gistsync.scan(id)

    override fun tail(lines: Int): String = if (loaded) Gistsync.recentLog(lines.toLong()) else ""

    companion object {
        /** Whether Syncthing's library has been loaded in this process (by a start). */
        @Volatile
        private var loaded = false

        @Volatile
        private var shared: SyncthingEngine? = null

        /** The app's one engine (Syncthing runs once per device, whatever the screen). */
        fun shared(context: Context): SyncthingEngine =
            shared ?: synchronized(this) { shared ?: SyncthingEngine(context).also { shared = it } }

        private fun strings(o: JSONObject): Map<String, String> = o.keys().asSequence().associateWith { o.optString(it) }

        private fun list(a: JSONArray?): List<String> = a?.let { (0 until it.length()).map { i -> it.getString(i) } }.orEmpty()
    }
}

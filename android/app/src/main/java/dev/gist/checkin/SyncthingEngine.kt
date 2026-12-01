package dev.gist.checkin

import android.content.Context
import gistsync.Gistsync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What automatic connections ([EasyConnect]) ask of Syncthing. Gist's is [SyncthingEngine];
 * the emulator tests also drive Syncthing's own program, as the other phone.
 *
 * Calls block: call them off the main thread.
 */
interface Syncthing {
    /** Whether this build has Syncthing (CI's builds do; release builds for 64-bit ARM phones). */
    val available: Boolean
    val running: Boolean

    /** Starts it (if it isn't running) and returns once it has. */
    fun start()

    /** Shuts it down, if it's running. */
    fun stop()

    /** This device's Syncthing ID (what another device adds to reach it). */
    fun deviceId(): String

    /** Syncthing's version, e.g. "v2.1.7". */
    fun version(): String

    /** Changes the options named in [changes] (the keys of Syncthing's config options), e.g. listen addresses. */
    fun setOptions(changes: JSONObject)

    /** Names this device (what other devices see while it waits to be accepted). */
    fun setName(name: String)

    /** The devices it knows: id → name. */
    fun devices(): Map<String, String>

    /** Adds (or replaces) device [id], reached at [addresses] ("dynamic": found by discovery). */
    fun addDevice(id: String, name: String, addresses: List<String> = listOf("dynamic"))

    /** Forgets device [id]. */
    fun removeDevice(id: String)

    /**
     * Adds folder [id] at [path] (send and receive), shared with [devices], or adds [devices]
     * to it if it's there already (keeping the ones it has).
     */
    fun shareFolder(id: String, label: String, path: String, devices: List<String> = emptyList())

    /** Stops sharing folder [id] (its files stay where they are). */
    fun removeFolder(id: String)

    /** Each folder's devices (other than this one): folder id → device ids. */
    fun folderDevices(): Map<String, List<String>>

    /** Devices that tried to connect and aren't known yet: id → the name they gave. */
    fun pendingDevices(): Map<String, String>

    /** Folders known devices offer that aren't shared with them here (yet): folder id → device ids. */
    fun pendingFolders(): Map<String, List<String>>

    /** The devices it's connected to right now. */
    fun connected(): Set<String>

    /** How much of folder [folder] device [device] has of ours, 0 to 100. */
    fun completion(folder: String, device: String): Double

    /** Asks it to look at folder [id] now (rather than when it next notices a change). */
    fun scan(id: String)

    /** The end of its log, for saying what went wrong. */
    fun tail(lines: Int = 20): String
}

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

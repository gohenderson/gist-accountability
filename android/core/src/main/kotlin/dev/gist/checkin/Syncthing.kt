package dev.gist.checkin

import org.json.JSONObject

/**
 * What automatic connections ([EasyConnect]) ask of Syncthing. On Android, SyncthingEngine (the
 * gomobile bridge);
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

package dev.gist.checkin

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * The other phone, in the emulator tests: Syncthing's own program (built by CI for the test APK,
 * libsyncthingpeer.so), as another device running Syncthing would be. Gist's own Syncthing runs
 * in the app's process ([SyncthingEngine]), and there's one per process, so the second one
 * runs as a program and is set up through its REST API, on a Unix socket in its own folder
 * (no network port, and Android's plain-HTTP rules don't apply to it).
 */
class PeerSyncthing(context: Context, val home: File) : Syncthing {
    private val tmp = context.applicationContext.cacheDir
    val binary = File(InstrumentationRegistry.getInstrumentation().context.applicationInfo.nativeLibraryDir, "libsyncthingpeer.so")
    private val socket = File(home, "api.sock")
    private var process: Process? = null
    private var apiKey = ""

    override val available: Boolean get() = binary.isFile
    override val running: Boolean get() = process?.isAlive == true

    @Synchronized
    override fun start() {
        if (running) return
        check(available) { "The test APK doesn't include Syncthing's program" }
        home.mkdirs()
        apiKey = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val pb = ProcessBuilder(
            binary.path, "serve",
            "--home=${home.path}",
            "--gui-address=unix://${socket.path}",
            "--gui-apikey=$apiKey",
            "--no-browser", "--no-restart", "--no-upgrade",
            "--log-file=${File(home, "syncthing.log").path}",
        ).redirectErrorStream(true).redirectOutput(File(home, "stdout.log"))
        pb.environment().apply {
            put("HOME", home.path)
            put("TMPDIR", tmp.path)
            put("STNODEFAULTFOLDER", "1")
            put("STNOUPGRADE", "1")
        }
        process = pb.start()
        val end = System.currentTimeMillis() + 60_000
        var last: Throwable? = null
        while (System.currentTimeMillis() < end) {
            if (!running) throw IllegalStateException("Syncthing exited (${process?.exitValue()}): ${tail()}")
            val answer = runCatching { JSONObject(call("GET", "/rest/system/ping")).optString("ping") == "pong" }
            if (answer.getOrDefault(false)) {
                setOptions(JSONObject().put("urAccepted", -1).put("crashReportingEnabled", false))
                return
            }
            last = answer.exceptionOrNull() ?: last
            Thread.sleep(250)
        }
        stop()
        throw IllegalStateException("Syncthing didn't answer within 60 s (last: $last): ${tail()}")
    }

    @Synchronized
    override fun stop() {
        val p = process ?: return
        if (p.isAlive) {
            runCatching { call("POST", "/rest/system/shutdown") }
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
        process = null
    }

    override fun deviceId(): String = JSONObject(call("GET", "/rest/system/status")).getString("myID")
    override fun version(): String = JSONObject(call("GET", "/rest/system/version")).getString("version")

    override fun setOptions(changes: JSONObject) {
        call("PATCH", "/rest/config/options", changes.toString())
    }

    override fun setName(name: String) {
        call("PATCH", "/rest/config/devices/${deviceId()}", JSONObject().put("name", name).toString())
    }

    override fun devices(): Map<String, String> = JSONArray(call("GET", "/rest/config/devices")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.associate { it.getString("deviceID") to it.optString("name") }
    }

    override fun addDevice(id: String, name: String, addresses: List<String>) {
        call("PUT", "/rest/config/devices/$id", JSONObject()
            .put("deviceID", id)
            .put("name", name)
            .put("addresses", JSONArray(addresses))
            .put("autoAcceptFolders", false)
            .toString())
    }

    override fun removeDevice(id: String) {
        call("DELETE", "/rest/config/devices/$id")
    }

    override fun shareFolder(id: String, label: String, path: String, devices: List<String>) {
        val existing = runCatching { JSONObject(call("GET", "/rest/config/folders/$id")) }.getOrNull()
        val have = existing?.optJSONArray("devices")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("deviceID") } }
            .orEmpty()
        val list = JSONArray((have + devices).distinct().map { JSONObject().put("deviceID", it) })
        if (existing != null) {
            call("PATCH", "/rest/config/folders/$id", JSONObject().put("devices", list).toString())
        } else {
            call("PUT", "/rest/config/folders/$id", JSONObject()
                .put("id", id).put("label", label).put("path", path).put("type", "sendreceive")
                .put("devices", list).put("fsWatcherEnabled", true).put("rescanIntervalS", 60)
                .toString())
        }
    }

    override fun removeFolder(id: String) {
        call("DELETE", "/rest/config/folders/$id")
    }

    override fun folderDevices(): Map<String, List<String>> {
        val me = deviceId()
        return JSONArray(call("GET", "/rest/config/folders")).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.associate { f ->
                val d = f.optJSONArray("devices") ?: JSONArray()
                f.getString("id") to (0 until d.length()).map { d.getJSONObject(it).getString("deviceID") }.filter { it != me }
            }
        }
    }

    override fun pendingDevices(): Map<String, String> = JSONObject(call("GET", "/rest/cluster/pending/devices")).let { o ->
        o.keys().asSequence().associateWith { o.optJSONObject(it)?.optString("name").orEmpty() }
    }

    override fun pendingFolders(): Map<String, List<String>> = JSONObject(call("GET", "/rest/cluster/pending/folders")).let { o ->
        o.keys().asSequence().associateWith { id ->
            o.optJSONObject(id)?.optJSONObject("offeredBy")?.keys()?.asSequence()?.toList().orEmpty()
        }
    }

    override fun connected(): Set<String> = JSONObject(call("GET", "/rest/system/connections")).optJSONObject("connections")?.let { o ->
        o.keys().asSequence().filter { o.optJSONObject(it)?.optBoolean("connected") == true }.toSet()
    } ?: emptySet()

    override fun completion(folder: String, device: String): Double =
        JSONObject(call("GET", "/rest/db/completion?folder=$folder&device=$device")).optDouble("completion", 0.0)

    override fun scan(id: String) {
        call("POST", "/rest/db/scan?folder=$id")
    }

    override fun tail(lines: Int): String = listOf(File(home, "stdout.log"), File(home, "syncthing.log"))
        .filter { it.isFile }
        .joinToString(" | ") { f -> f.readLines().takeLast(lines).joinToString(" / ") }

    /**
     * One REST call over the Unix socket (HTTP/1.1, one request per connection); its body. A
     * connection dropped before the answer (now and then, as the program is busy) is tried
     * again.
     */
    fun call(method: String, path: String, body: String? = null): String {
        var attempt = 0
        while (true) {
            try {
                return once(method, path, body)
            } catch (e: java.io.IOException) {
                if (++attempt >= 4) throw e
                Thread.sleep(250L * attempt)
            }
        }
    }

    private fun once(method: String, path: String, body: String?): String {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 10_000
            val bytes = body?.toByteArray() ?: ByteArray(0)
            val head = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: localhost\r\n")
                append("X-API-Key: $apiKey\r\n")
                append("Connection: close\r\n")
                if (body != null) append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n\r\n")
            }
            s.outputStream.apply {
                write(head.toByteArray())
                write(bytes)
                flush()
            }
            val input = s.inputStream
            val status = line(input).split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val headers = generateSequence { line(input).takeIf { it.isNotEmpty() } }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val text = when {
                headers["transfer-encoding"]?.contains("chunked") == true -> chunked(input)
                headers["content-length"] != null -> exactly(input, headers.getValue("content-length").toInt())
                else -> input.readBytes()
            }.decodeToString()
            if (status !in 200..299) throw IllegalStateException("Syncthing $method $path: HTTP $status $text")
            return text
        }
    }

    private fun line(input: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
        }
        return b.toString(Charsets.UTF_8.name())
    }

    private fun exactly(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val k = input.read(out, read, n - read)
            if (k < 0) break
            read += k
        }
        return out.copyOf(read)
    }

    private fun chunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = line(input).substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) break
            out.write(exactly(input, size))
            line(input)
        }
        return out.toByteArray()
    }
}

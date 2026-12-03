package dev.gist.checkin

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gist's Go core (shared/core/gistcore) on the phone: gomobile's `gistcore.Gistcore`, in the
 * same library as Syncthing (gistsync.aar). The library loads on the first call, not at start,
 * and how long that took is kept for Diagnostics ([GoCoreLog]).
 */
class GoCoreOnPhone(private val app: Context) : GoCoreCalls {
    private val ready: Boolean by lazy {
        val t0 = SystemClock.elapsedRealtime()
        Gistcore.version()
        GoCoreLog.loaded(app, SystemClock.elapsedRealtime() - t0)
        true
    }

    override fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean): String {
        check(ready)
        return Gistcore.dayForAlarm(date, hour.toLong(), aboutYesterday)
    }

    override fun lastDays(n: Int, today: String): List<String> {
        check(ready)
        return strings(Gistcore.lastDays(n.toLong(), today))
    }

    private fun strings(json: String): List<String> = JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } }

    companion object {
        /**
         * Whether this build has the Go core: gomobile's runtime class `go.Seq` is in the APK
         * (the stand-in in src/nosyncthing has none). Looked up without loading the library.
         */
        fun inBuild(context: Context): Boolean =
            runCatching { Class.forName("go.Seq", false, context.classLoader) }.isSuccess

        fun debuggable(context: Context): Boolean =
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        /**
         * At start: debug builds run both cores and keep any difference; release builds use the
         * Kotlin core until a piece has matched for a release (see shared/core/README.md).
         */
        fun install(app: Context) {
            if (!inBuild(app)) return
            GoCore.go = GoCoreOnPhone(app)
            GoCore.default = if (debuggable(app)) GoCore.Use.BOTH else GoCore.Use.KOTLIN
            GoCore.onDifference = { GoCoreLog.difference(app, it) }
        }
    }
}

/** The app: sets up the Go core before anything else runs, in every process start. */
class GistApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GoCoreOnPhone.install(this)
    }
}

/**
 * What Diagnostics shows about the Go core, kept on this device (not a profile, not synced or
 * backed up): how long loading it took, how long alarms took to sound, and the last differences
 * between the Kotlin and Go cores.
 */
object GoCoreLog {
    const val KEEP = 10
    private fun prefs(context: Context) = SharedPrefs(Db.get(context).core.prefs("~device", "go-core"))

    /** Set when the Go core loads in this process: how long it took (ms). */
    @Volatile var loadedMs: Long? = null
        private set

    fun loaded(context: Context, ms: Long) {
        loadedMs = ms
        val during = if (AlarmTiming.inAlarm()) " (during an alarm)" else ""
        runCatching { prefs(context).edit().putString(K_LOAD, "$ms ms$during").commit() }
    }

    fun lastLoad(context: Context): String? = prefs(context).getString(K_LOAD, null)

    fun difference(context: Context, d: GoCore.Difference) = add(context, K_DIFFERENCES, JSONObject()
        .put("piece", d.piece).put("input", d.input).put("kotlin", d.kotlin).put("go", d.go)
        .put("at", System.currentTimeMillis()))

    fun differences(context: Context): List<JSONObject> = list(context, K_DIFFERENCES)

    fun alarm(context: Context, entry: JSONObject) = add(context, K_ALARMS, entry)

    fun alarms(context: Context): List<JSONObject> = list(context, K_ALARMS)

    fun clear(context: Context) {
        prefs(context).edit().remove(K_DIFFERENCES).remove(K_ALARMS).remove(K_LOAD).commit()
    }

    /** Most recent first, at most [KEEP]. */
    private fun list(context: Context, key: String): List<JSONObject> {
        val a = runCatching { JSONArray(prefs(context).getString(key, null) ?: "[]") }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    @Synchronized private fun add(context: Context, key: String, entry: JSONObject) {
        runCatching {
            val all = listOf(entry) + list(context, key)
            prefs(context).edit().putString(key, JSONArray(all.take(KEEP)).toString()).commit()
        }
    }

    private const val K_LOAD = "load"
    private const val K_DIFFERENCES = "differences"
    private const val K_ALARMS = "alarms"
}

/**
 * How long an alarm takes from Android waking Gist ([received], in AlarmReceiver) to the sound
 * starting ([sounded], in AlarmService), with whether the process had just started and whether
 * the Go core loaded in it: Go loading at an alarm's cold start mustn't delay the sound.
 */
object AlarmTiming {
    /** A process this young when the alarm arrived was started for it. */
    const val COLD_MS = 5_000L
    private const val STALE_MS = 60_000L

    @Volatile private var receivedAt = 0L
    @Volatile private var cold = false

    fun received() {
        receivedAt = SystemClock.elapsedRealtime()
        cold = receivedAt - Process.getStartElapsedRealtime() < COLD_MS
    }

    fun inAlarm(): Boolean = receivedAt != 0L && SystemClock.elapsedRealtime() - receivedAt < STALE_MS

    fun sounded(context: Context) {
        val at = receivedAt
        receivedAt = 0L
        if (at == 0L) return
        val ms = SystemClock.elapsedRealtime() - at
        if (ms > STALE_MS) return
        GoCoreLog.alarm(context, entry(ms, cold, GoCoreLog.loadedMs, System.currentTimeMillis()))
    }

    fun entry(ms: Long, cold: Boolean, goLoadMs: Long?, at: Long): JSONObject = JSONObject()
        .put("ms", ms).put("cold", cold).put("at", at).apply { if (goLoadMs != null) put("goLoadMs", goLoadMs) }

    /** "140 ms, cold start, Go loaded in 30 ms" */
    fun describe(e: JSONObject): String = buildString {
        append("${e.optLong("ms")} ms")
        append(if (e.optBoolean("cold")) ", cold start" else ", app running")
        if (e.has("goLoadMs")) append(", Go loaded in ${e.optLong("goLoadMs")} ms") else append(", Go not loaded")
    }
}

package dev.gist.checkin

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * Developer mode: tap the About page's header 7 times. It's for this device (every profile),
 * and puts Diagnostics in the ☰ menu.
 */
object DeveloperMode {
    const val TAPS = 7
    private fun prefs(context: Context) = SharedPrefs(Db.get(context).core.prefs(DEVICE, "developer"))

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(K_ON, false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_ON, on).commit()
    }

    /** Not a profile: this device's own settings. */
    private const val DEVICE = "~device"
    private const val K_ON = "on"
}

/** How busy the app is, measured from two samples of its CPU time ([percent]). */
object CpuUse {
    /**
     * The app's share of the phone's CPU between two samples: CPU time used ([cpuMs], all its
     * threads) over the time passed ([wallMs]) on all [cores]. 100 means every core, flat out.
     */
    fun percent(cpuMs: Long, wallMs: Long, cores: Int): Double =
        if (wallMs <= 0 || cores <= 0) 0.0 else (cpuMs.toDouble() / (wallMs.toDouble() * cores) * 100).coerceIn(0.0, 100.0)

    /** The same, as a share of one core (can pass 100 with several threads busy). */
    fun ofOneCore(cpuMs: Long, wallMs: Long): Double =
        if (wallMs <= 0) 0.0 else (cpuMs.toDouble() / wallMs * 100).coerceAtLeast(0.0)
}

/**
 * Diagnostics (developer mode): how the app is doing, every second: CPU, memory, threads,
 * battery, storage, the database, and Gist's Syncthing. Copy puts it all on the clipboard,
 * for a bug report.
 */
class DiagnosticsActivity : BaseActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private val values = LinkedHashMap<String, TextView>()
    private var lastCpu = Process.getElapsedCpuTime()
    private var lastWall = SystemClock.elapsedRealtime()
    @Volatile private var syncthing: List<Pair<String, String>> = listOf("Syncthing" to "…")
    private var ticks = 0

    private val tick = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column()
        col.add(header("Diagnostics", "Updated every second"))
        for ((title, rows) in sections()) {
            val c = card()
            c.add(sectionTitle(title))
            rows.forEach { (key, name) -> c.add(line(key, name), dp(6)) }
            if (title == "Go core" && GoCoreOnPhone.inBuild(this)) {
                c.add(textButton("Run speed test") { speedTest() }.apply { tag = "go-speed-test" }, dp(6))
            }
            col.add(c, dp(12))
        }
        col.add(primaryButton("Copy") { copy() }.apply { tag = "diagnostics-copy" }, dp(16))
        col.add(textButton("Turn off developer mode") {
            DeveloperMode.setOn(this, false)
            toast("Developer mode is off")
            finish()
        }.apply { tag = "developer-off" }, dp(8))
        setContentView(screen(col))
    }

    override fun onResume() {
        super.onResume()
        lastCpu = Process.getElapsedCpuTime()
        lastWall = SystemClock.elapsedRealtime()
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    private fun sections() = listOf(
        "App" to listOf("cpu" to "CPU (all cores)", "cpu-core" to "CPU (one core)", "threads" to "Threads",
            "uptime" to "Running for"),
        "Memory" to listOf("pss" to "Used (PSS)", "java-heap" to "Java heap", "native-heap" to "Native heap",
            "system-memory" to "Phone's free memory"),
        "Phone" to listOf("battery" to "Battery", "power-saver" to "Battery saver", "storage" to "Free storage",
            "database" to "Database", "version" to "Versions"),
        "Syncthing" to listOf("syncthing" to "Syncthing"),
        "Go core" to listOf("go-core" to "Go core", "go-load" to "Last load", "go-alarms" to "Alarm to sound",
            "go-differences" to "Differences", "go-effects" to "Effects waiting", "go-speed" to "Speed test (p50 / p95)"),
    )

    /**
     * Runs the Go core's speed test off the main thread and keeps the result. Any build: it
     * uses a database in memory, never gist.db, and loads the Go core only when you ask.
     * While it runs, the row says which step it's on.
     */
    private fun speedTest() {
        if (speedRunning != null) return toast("The speed test is already running")
        speedRunning = "Starting…"
        toast("Running the speed test…")
        val app = applicationContext
        Thread {
            runCatching { (GoCore.go as? GoCoreOnPhone)?.load() } // so Last load says how long it took
            val kind = if (GoCoreOnPhone.debuggable(app)) "debug build" else "release build"
            val text = try {
                "On a $kind:\n" + GoBench.run { step -> speedRunning = "Running… $step of ${GoBench.STEPS}" }.joinToString("\n") { it.describe() }
            } catch (e: Throwable) {
                "Failed: ${e.javaClass.simpleName}: ${e.message}"
            }
            speedLast = text
            GoCoreLog.setSpeed(app, text)
            speedRunning = null
            runOnUiThread { toast("Speed test done") }
        }.start()
    }

    private fun line(key: String, name: String): LinearLayout = row().apply {
        addWeighted(label(name, 15f))
        val v = label("…", 15f, bold = true).apply {
            tag = "diag:$key"
            gravity = android.view.Gravity.END
        }
        values[key] = v
        addWrapped(v)
    }

    private fun set(key: String, text: String) {
        values[key]?.text = text
    }

    private fun update() {
        val cpu = Process.getElapsedCpuTime()
        val wall = SystemClock.elapsedRealtime()
        val cores = Runtime.getRuntime().availableProcessors()
        set("cpu", "%.1f%% of %d cores".format(CpuUse.percent(cpu - lastCpu, wall - lastWall, cores), cores))
        set("cpu-core", "%.1f%%".format(CpuUse.ofOneCore(cpu - lastCpu, wall - lastWall)))
        lastCpu = cpu
        lastWall = wall
        set("threads", Thread.getAllStackTraces().size.toString())
        set("uptime", duration(wall - Process.getStartElapsedRealtime()))

        val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        set("pss", mb(mem.totalPss * 1024L))
        val rt = Runtime.getRuntime()
        set("java-heap", "${mb(rt.totalMemory() - rt.freeMemory())} of ${mb(rt.maxMemory())}")
        set("native-heap", mb(Debug.getNativeHeapAllocatedSize()))
        val am = getSystemService(ActivityManager::class.java)
        val sys = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        set("system-memory", "${mb(sys.availMem)} of ${mb(sys.totalMem)}${if (sys.lowMemory) " (low)" else ""}")

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val battery = if (Build.VERSION.SDK_INT >= 33) registerReceiver(null, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(null, filter)
        val level = battery?.let { b ->
            val l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val charging = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
        set("battery", (level?.let { "$it%" } ?: "?") + if (charging) ", charging" else "")
        set("power-saver", if (getSystemService(PowerManager::class.java).isPowerSaveMode) "On" else "Off")
        val stat = runCatching { StatFs(GistRoot.storage.path) }.getOrNull()
        set("storage", stat?.let { "${mb(it.availableBytes)} of ${mb(it.totalBytes)}" } ?: "?")
        set("database", mb(getDatabasePath(Db.NAME).length()))
        set("version", "Gist ${versionName()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MODEL}")

        updateGoCore()
        set("syncthing", syncthing.joinToString("\n") { (k, v) -> if (k == "Syncthing") v else "$k: $v" })
        if (ticks++ % 5 == 0) Thread { syncthing = syncthingNow() }.start()
    }

    /**
     * Gist's Go core: whether it's here and which core answers, how long it took to load, how
     * long recent alarms took to sound, and differences between the Kotlin and Go cores.
     */
    private fun updateGoCore() {
        set("go-core", when {
            !GoCoreOnPhone.inBuild(this) -> "Not in this build"
            GoCore.default == GoCore.Use.BOTH -> "Kotlin and Go, compared"
            else -> "Kotlin (Go in the build)"
        })
        set("go-load", GoCoreLog.lastLoad(this) ?: "Not loaded yet")
        set("go-speed", speedRunning ?: GoCoreLog.speed(this) ?: speedLast ?: "Not run")
        val alarms = GoCoreLog.alarms(this).take(3)
        set("go-alarms", if (alarms.isEmpty()) "None yet" else alarms.joinToString("\n") { AlarmTiming.describe(it) })
        val effects = runCatching { Effects.all(Db.get(this).core) }.getOrDefault(emptyList())
        set("go-effects", if (effects.isEmpty()) "None" else "${effects.size}" +
            effects.count { it.failures > 0 }.let { if (it > 0) ", $it failed (last: ${effects.first { e -> e.failures > 0 }.let { e -> "${e.kind} ${e.key}" }})" else "" })
        val diffs = GoCoreLog.differences(this)
        set("go-differences", if (diffs.isEmpty()) "None" else
            "${diffs.size}${if (diffs.size >= GoCoreLog.KEEP) "+" else ""}, last: " + diffs[0].let {
                "${it.optString("piece")} ${it.optString("input")}: Kotlin ${it.optString("kotlin")}, Go ${it.optString("go")}" +
                    " (core ${it.optString("core", "?")}, app ${it.optString("app", "?")})"
            })
    }

    /** Gist's own Syncthing (automatic connections): whether it runs, and its memory and uptime. */
    private fun syncthingNow(): List<Pair<String, String>> {
        val engine = SyncthingEngine.shared(this)
        if (!engine.available) return listOf("Syncthing" to "Not in this build")
        if (!EasyConnect.isOn(this) || !engine.running) return listOf("Syncthing" to "Not running (automatic connections are off)")
        return try {
            val s = engine.status()
            buildList {
                add("Syncthing" to "Running")
                if (s.has("sys")) add("Memory" to mb(s.getLong("sys")))
                if (s.has("alloc")) add("In use" to mb(s.getLong("alloc")))
                if (s.has("goroutines")) add("Goroutines" to s.getInt("goroutines").toString())
                if (s.has("uptime")) add("Running for" to duration(s.getLong("uptime") * 1000))
            }
        } catch (e: Exception) {
            listOf("Syncthing" to "Running, not answering")
        }
    }

    private fun copy() {
        val text = buildString {
            for ((title, rows) in sections()) {
                appendLine(title)
                rows.forEach { (key, name) -> appendLine("  $name: ${values[key]?.text}") }
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Gist diagnostics", text))
        toast("Copied")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "dev"
    } catch (e: Exception) {
        "dev"
    }

    companion object {
        /** The speed test's progress while it runs (it keeps going if the page closes). */
        @Volatile var speedRunning: String? = null

        /** Its last result, in case keeping it failed. */
        @Volatile var speedLast: String? = null

        fun intent(context: Context) = Intent(context, DiagnosticsActivity::class.java)

        fun mb(bytes: Long): String = if (bytes < 1024 * 1024) "${bytes / 1024} KB" else "%.1f MB".format(bytes / 1048576.0)

        fun duration(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return when {
                s < 60 -> "${s}s"
                s < 3600 -> "${s / 60}m ${s % 60}s"
                s < 86400 -> "${s / 3600}h ${s / 60 % 60}m"
                else -> "${s / 86400}d ${s / 3600 % 24}h"
            }
        }
    }
}

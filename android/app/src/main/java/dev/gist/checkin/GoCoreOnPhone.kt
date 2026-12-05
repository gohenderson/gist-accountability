package dev.gist.checkin

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import gistcore.Gistcore
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Base64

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

    override fun newKeyPair(): Pair<String, String> {
        val o = JSONObject(go { Gistcore.newKeyPair() })
        return o.getString("public") to o.getString("private")
    }

    override fun checkKeyPair(public: String, private: String) = go { Gistcore.checkKeyPair(public, private) }
    override fun sharedKey(myPrivate: String, theirPublic: String, linkId: String): ByteArray =
        bytes(go { Gistcore.sharedKey(myPrivate, theirPublic, linkId) })
    override fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
        bytes(go { Gistcore.hkdf(secret, salt, info, length.toLong()) })
    override fun pairCode(keyA: String, keyB: String): String = go { Gistcore.pairCode(keyA, keyB) }
    override fun seal(key: ByteArray, label: String, plain: ByteArray): ByteArray = bytes(go { Gistcore.seal(key, label, plain) })

    /** Null when it doesn't open (the Go core says why with an error). */
    override fun open(key: ByteArray, label: String, sealed: ByteArray): ByteArray? =
        try { go { Gistcore.open(key, label, sealed) } } catch (e: Exception) { null }

    override fun fingerprint(publicKey: String): ByteArray = bytes(go { Gistcore.fingerprint(publicKey) })
    override fun newToken(): ByteArray = bytes(go { Gistcore.newToken() })
    override fun joinProof(token: ByteArray, scope: String, side: String, publicKey: String, joinedAt: Long): String =
        go { Gistcore.joinProof(token, scope, side, publicKey, joinedAt) }
    override fun base32(bytes: ByteArray): String = go { Gistcore.base32(bytes) }
    override fun unbase32(text: String): ByteArray? = try { bytes(go { Gistcore.unbase32(text) }) } catch (e: Exception) { null }
    override fun inviteCode(kind: Char, fingerprint: ByteArray, token: ByteArray): String =
        go { Gistcore.inviteCode(kind.toString(), fingerprint, token) }

    override fun parseInvite(text: String): LinkInvite? {
        val s = go { Gistcore.parseInvite(text) }
        if (s.isEmpty()) return null
        val o = JSONObject(s)
        val b64 = Base64.getDecoder()
        return LinkInvite(o.getString("kind")[0], b64.decode(o.getString("fingerprint")), b64.decode(o.getString("token")))
    }

    override fun answerFile(deviceId: String): String = go { Gistcore.answerFile(deviceId) }
    override fun encodePreview(preview: ConnectPreview): String = go {
        Gistcore.encodePreview(JSONObject().put("name", preview.name ?: JSONObject.NULL).put("device", preview.device ?: JSONObject.NULL)
            .put("sample", JSONArray(preview.sample)).put("count", preview.count).toString())
    }
    override fun decodePreview(text: String): ConnectPreview? = preview(go { Gistcore.decodePreview(text) })
    override fun sealPreview(token: ByteArray, encoded: String): ByteArray = bytes(go { Gistcore.sealPreview(token, encoded) })
    override fun openPreview(token: ByteArray, sealed: ByteArray): ConnectPreview? = preview(go { Gistcore.openPreview(token, sealed) })
    override fun declineMark(token: ByteArray): ByteArray = bytes(go { Gistcore.declineMark(token) })

    override fun easyCodeQr(code: EasyConnect.Code): String = go {
        val b64 = Base64.getEncoder()
        Gistcore.easyCodeQR(JSONObject().put("kind", code.invite.kind.toString())
            .put("fingerprint", b64.encodeToString(code.invite.fingerprint)).put("token", b64.encodeToString(code.invite.token))
            .put("deviceId", code.deviceId).put("folderId", code.folderId).put("name", code.name ?: JSONObject.NULL).toString())
    }

    override fun parseEasyCode(text: String): EasyConnect.Code? {
        val s = go { Gistcore.parseEasyCode(text) }
        if (s.isEmpty()) return null
        val o = JSONObject(s)
        val b64 = Base64.getDecoder()
        return EasyConnect.Code(LinkInvite(o.getString("kind")[0], b64.decode(o.getString("fingerprint")), b64.decode(o.getString("token"))),
            o.getString("deviceId"), o.getString("folderId"), if (o.isNull("name")) null else o.getString("name"))
    }

    override fun deviceId(raw: String): String? = go { Gistcore.deviceID(raw) }.ifEmpty { null }
    override fun easyTag(token: ByteArray): String = go { Gistcore.easyTag(token) }
    override fun devicesFolderId(groupId: String): String = go { Gistcore.devicesFolderID(groupId) }
    override fun linkFolderId(linkId: String): String = go { Gistcore.linkFolderID(linkId) }
    override fun setupId(tag: String): String = go { Gistcore.setupID(tag) }
    override fun devicesLabel(profileName: String): String = go { Gistcore.devicesLabel(profileName) }
    override fun folderCode(id: String, length: Int): String = go { Gistcore.folderCode(id, length.toLong()) }
    override fun safeName(name: String): String = go { Gistcore.safeName(name) }
    override fun folderName(id: String, profileName: String, taken: List<String>): String =
        go { Gistcore.folderName(id, profileName, JSONArray(taken).toString()) }
    override fun newId(): String = go { Gistcore.newID() }

    override fun repeatMatches(repeat: Repeat, date: LocalDate): Boolean = go { Gistcore.repeatMatches(repeat.toJson().toString(), date.toString()) }

    override fun occurrences(c: Checkin, now: ZonedDateTime, count: Int): List<Occurrence> {
        val a = JSONArray(go { Gistcore.occurrences(AlarmPlan.planJson(c), now.toInstant().toEpochMilli(), TimeContext.around(now), count.toLong()) })
        return (0 until a.length()).map { i -> a.getJSONObject(i).let { Occurrence(c.times[it.getInt("time")], it.getLong("at"), it.getString("day")) } }
    }

    override fun nextTrigger(hour: Int, minute: Int, now: ZonedDateTime): Long =
        go { Gistcore.nextTrigger(hour.toLong(), minute.toLong(), now.toInstant().toEpochMilli(), TimeContext.around(now)) }

    override fun nearestTime(c: Checkin, at: LocalTime): AlarmTime {
        val times = JSONArray(c.times.map { JSONObject().put("hour", it.hour).put("minute", it.minute) }).toString()
        val i = go { Gistcore.nearestTime(times, at.hour.toLong(), at.minute.toLong()) }.toInt()
        return if (i < 0) AlarmTime(at.hour, at.minute) else c.times[i]
    }

    override fun inWindow(t: Trigger, now: LocalTime): Boolean =
        go { Gistcore.triggerInWindow(t.toJson().toString(), now.hour.toLong(), now.minute.toLong()) }

    override fun conditionsHold(t: Trigger, now: LocalDateTime, rangToday: Boolean): Boolean =
        go { Gistcore.triggerConditions(t.toJson().toString(), now.toLocalDate().toString(), now.hour.toLong(), now.minute.toLong(), rangToday) }

    override fun placeEventRings(c: Checkin, t: Trigger, entering: Boolean, now: LocalDateTime, rangToday: Boolean): Boolean = go {
        Gistcore.placeEventRings(c.enabled, t.toJson().toString(), entering, now.toLocalDate().toString(), now.hour.toLong(), now.minute.toLong(), rangToday)
    }

    override fun runEventRings(c: Checkin, t: Trigger, finishedMinutes: Int?, now: LocalDateTime, rangToday: Boolean): Boolean = go {
        Gistcore.runEventRings(c.enabled, t.toJson().toString(), (finishedMinutes ?: -1).toLong(), now.toLocalDate().toString(),
            now.hour.toLong(), now.minute.toLong(), rangToday)
    }

    override fun runProgressRings(c: Checkin, t: Trigger, minutes: Int, now: LocalDateTime, rangToday: Boolean): Boolean = go {
        Gistcore.runProgressRings(c.enabled, t.toJson().toString(), minutes.toLong(), now.toLocalDate().toString(),
            now.hour.toLong(), now.minute.toLong(), rangToday)
    }

    override fun locationAllows(where: String, place: Place?, distanceM: Double?): Boolean =
        go { Gistcore.locationAllows(where, place?.toJson()?.toString() ?: "", distanceM ?: 0.0, distanceM != null) }

    override fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = go { Gistcore.distanceM(lat1, lon1, lat2, lon2) }

    override fun parseCoordinates(text: String): Pair<Double, Double>? {
        val s = go { Gistcore.parseCoordinates(text) }
        if (s.isEmpty()) return null
        val a = JSONArray(s)
        return a.getDouble(0) to a.getDouble(1)
    }

    override fun mathProblem(level: Int, seed: Long): MathGen.Problem {
        val o = JSONObject(go { Gistcore.mathProblem(level.toLong(), seed) })
        return MathGen.Problem(o.getString("text"), o.getLong("answer"))
    }

    override fun dayMark(q: Question, day: Map<String, SlotResult>): Mark =
        Mark.valueOf(go { Gistcore.dayMark(NumbersJson.question(q).toString(), NumbersJson.day(day).toString()) })

    override fun loggedDays(results: Map<String, Map<String, SlotResult>>, days: List<String>): List<String> =
        NumbersJson.stringList(go { Gistcore.loggedDays(NumbersJson.results(results), NumbersJson.strings(days)) })

    override fun dayOnTrack(questions: List<Question>, day: Map<String, SlotResult>): Boolean =
        go { Gistcore.dayOnTrack(NumbersJson.questions(questions), NumbersJson.day(day).toString()) }

    override fun score(questions: List<Question>, results: Map<String, Map<String, SlotResult>>, days: List<String>): Double? =
        go { Gistcore.score(NumbersJson.questions(questions), NumbersJson.results(results), NumbersJson.strings(days)) }.takeIf { it >= 0 }

    override fun average(scores: List<Double?>): Double? =
        go { Gistcore.averageScore(JSONArray(scores.map { it ?: JSONObject.NULL }).toString()) }.takeIf { it >= 0 }

    override fun timingDays(results: Map<String, Map<String, SlotResult>>, days: List<String>): List<Timing.Day> {
        val a = JSONArray(go { Gistcore.timingDays(NumbersJson.results(results), NumbersJson.strings(days)) })
        return (0 until a.length()).map { i ->
            a.getJSONObject(i).let { Timing.Day(it.getString("day"), if (it.isNull("start")) null else it.getInt("start"), it.getInt("steps")) }
        }
    }

    override fun median(values: List<Int>): Int? = go { Gistcore.median(JSONArray(values).toString()) }.toInt().takeIf { it >= 0 }

    override fun groupSort(checkins: List<Checkin>, how: String, next: Map<Int, Long?>, score: Map<Int, Double?>): List<Int> =
        NumbersJson.stringList(go { Gistcore.groupSort(NumbersJson.items(checkins, next, score), how) }).map { it.toInt() }

    override fun groupByCategory(checkins: List<Checkin>, order: List<String>): List<Pair<String, List<Int>>> {
        val a = JSONArray(go { Gistcore.groupByCategory(NumbersJson.items(checkins), NumbersJson.strings(order)) })
        return (0 until a.length()).map { i ->
            a.getJSONObject(i).let { it.getString("name") to NumbersJson.stringList(it.getJSONArray("items").toString()).map { p -> p.toInt() } }
        }
    }

    override fun groupKey(category: String): String = go { Gistcore.groupKey(category) }
    override fun groupMove(shown: List<String>, from: Int, to: Int): List<String> =
        NumbersJson.stringList(go { Gistcore.groupMove(NumbersJson.strings(shown), from.toLong(), to.toLong()) })
    override fun groupCategories(checkins: List<Checkin>): List<String> =
        NumbersJson.stringList(go { Gistcore.groupCategories(NumbersJson.items(checkins)) })
    override fun groupReorderWithin(all: List<String>, group: List<String>, from: Int, to: Int): List<String> =
        NumbersJson.stringList(go { Gistcore.groupReorderWithin(NumbersJson.strings(all), NumbersJson.strings(group), from.toLong(), to.toLong()) })
    override fun groupAllFolded(groups: Set<String>, folded: Set<String>): Boolean =
        go { Gistcore.groupAllFolded(NumbersJson.strings(groups), NumbersJson.strings(folded)) }

    override fun runStep(config: RunDetector.Config, state: RunDetector.State, tick: Boolean, t: Long, total: Long): Pair<RunDetector.State, RunDetector.Event?> {
        val o = JSONObject(go { Gistcore.runStep(config.toJson().toString(), state.toJson().toString(), tick, t, total) })
        val e = o.optJSONObject("event")?.let {
            if (it.getString("kind") == "started") RunDetector.Event.Started(it.optLong("at"))
            else RunDetector.Event.Finished(it.optLong("startedAt"), it.optLong("endedAt"))
        }
        return RunDetector.State.fromJson(o.getJSONObject("state")) to e
    }

    override fun runCadence(config: RunDetector.Config, state: RunDetector.State, now: Long): Double =
        go { Gistcore.runCadence(config.toJson().toString(), state.toJson().toString(), now) }

    override fun normalizeCheckin(json: String): String = go { Gistcore.normalizeCheckin(json) }

    override fun run(tx: SqlTx, request: String): String = go { Gistcore.run(GoSql(tx), request) }

    /** Loads the library now if it isn't yet (and times it, for Diagnostics). */
    fun load() {
        check(ready)
    }

    /** Every call: the first one loads the library (and times it). */
    private inline fun <T> go(call: () -> T): T {
        check(ready)
        return call()
    }

    private fun strings(json: String): List<String> = JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } }

    /** gomobile gives an empty Go slice as null. */
    private fun bytes(b: ByteArray?): ByteArray = b ?: ByteArray(0)

    private fun preview(json: String): ConnectPreview? {
        if (json.isEmpty()) return null
        val o = JSONObject(json)
        return ConnectPreview(
            name = if (o.isNull("name")) null else o.getString("name"),
            device = if (o.isNull("device")) null else o.getString("device"),
            sample = strings(o.getJSONArray("sample").toString()),
            count = o.getInt("count"),
        )
    }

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
        PhoneEffects.runAll(this)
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

    /** A difference, with the Go core's contract version and the app's build, to reproduce it. */
    fun difference(context: Context, d: GoCore.Difference) = add(context, K_DIFFERENCES, JSONObject()
        .put("piece", d.piece).put("input", d.input).put("kotlin", d.kotlin).put("go", d.go)
        .put("core", runCatching { Gistcore.version() }.getOrDefault("?")).put("app", appBuild(context))
        .put("at", System.currentTimeMillis()))

    private fun appBuild(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    }.getOrDefault("?")

    fun differences(context: Context): List<JSONObject> = list(context, K_DIFFERENCES)

    fun alarm(context: Context, entry: JSONObject) = add(context, K_ALARMS, entry)

    fun alarms(context: Context): List<JSONObject> = list(context, K_ALARMS)

    /** The last speed test's lines (GoBench), with when it ran. */
    fun speed(context: Context): String? = prefs(context).getString(K_SPEED, null)

    fun setSpeed(context: Context, text: String) {
        val at = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date())
        runCatching { prefs(context).edit().putString(K_SPEED, "$text\n($at)").commit() }
            .onFailure { android.util.Log.w("Gist", "Couldn't keep the speed test's result", it) }
    }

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
    private const val K_SPEED = "speed"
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

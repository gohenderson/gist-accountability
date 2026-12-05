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
    @JvmStatic fun newKeyPair(): String = missing()
    @JvmStatic fun checkKeyPair(public: String, private: String): Unit = missing()
    @JvmStatic fun sharedKey(myPrivate: String, theirPublic: String, linkID: String): ByteArray = missing()
    @JvmStatic fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Long): ByteArray = missing()
    @JvmStatic fun pairCode(keyA: String, keyB: String): String = missing()
    @JvmStatic fun seal(key: ByteArray, label: String, plain: ByteArray): ByteArray = missing()
    @JvmStatic fun open(key: ByteArray, label: String, sealed: ByteArray): ByteArray = missing()
    @JvmStatic fun fingerprint(publicKey: String): ByteArray = missing()
    @JvmStatic fun newToken(): ByteArray = missing()
    @JvmStatic fun joinProof(token: ByteArray, scope: String, side: String, publicKey: String, joinedAt: Long): String = missing()
    @JvmStatic fun base32(b: ByteArray): String = missing()
    @JvmStatic fun unbase32(text: String): ByteArray = missing()
    @JvmStatic fun inviteCode(kind: String, fingerprint: ByteArray, token: ByteArray): String = missing()
    @JvmStatic fun parseInvite(text: String): String = missing()
    @JvmStatic fun answerFile(deviceID: String): String = missing()
    @JvmStatic fun encodePreview(preview: String): String = missing()
    @JvmStatic fun decodePreview(text: String): String = missing()
    @JvmStatic fun sealPreview(token: ByteArray, encoded: String): ByteArray = missing()
    @JvmStatic fun openPreview(token: ByteArray, sealed: ByteArray): String = missing()
    @JvmStatic fun declineMark(token: ByteArray): ByteArray = missing()
    @JvmStatic fun easyCodeQR(code: String): String = missing()
    @JvmStatic fun parseEasyCode(text: String): String = missing()
    @JvmStatic fun deviceID(raw: String): String = missing()
    @JvmStatic fun easyTag(token: ByteArray): String = missing()
    @JvmStatic fun devicesFolderID(groupID: String): String = missing()
    @JvmStatic fun linkFolderID(linkID: String): String = missing()
    @JvmStatic fun setupID(tag: String): String = missing()
    @JvmStatic fun devicesLabel(profileName: String): String = missing()
    @JvmStatic fun folderCode(id: String, length: Long): String = missing()
    @JvmStatic fun safeName(name: String): String = missing()
    @JvmStatic fun folderName(id: String, profileName: String, taken: String): String = missing()
    @JvmStatic fun newID(): String = missing()
    @JvmStatic fun zoneOffset(zoneJSON: String, ms: Long): Long = missing()
    @JvmStatic fun zoneResolve(zoneJSON: String, date: String, hour: Long, minute: Long): Long = missing()
    @JvmStatic fun repeatMatches(repeat: String, date: String): Boolean = missing()
    @JvmStatic fun occurrences(planJSON: String, now: Long, zoneJSON: String, count: Long): String = missing()
    @JvmStatic fun nextTrigger(hour: Long, minute: Long, now: Long, zoneJSON: String): Long = missing()
    @JvmStatic fun nearestTime(times: String, hour: Long, minute: Long): Long = missing()
    @JvmStatic fun triggerInWindow(triggerJSON: String, hour: Long, minute: Long): Boolean = missing()
    @JvmStatic fun triggerConditions(triggerJSON: String, date: String, hour: Long, minute: Long, rangToday: Boolean): Boolean = missing()
    @JvmStatic fun placeEventRings(enabled: Boolean, triggerJSON: String, entering: Boolean, date: String, hour: Long, minute: Long, rangToday: Boolean): Boolean = missing()
    @JvmStatic fun runEventRings(enabled: Boolean, triggerJSON: String, finished: Long, date: String, hour: Long, minute: Long, rangToday: Boolean): Boolean = missing()
    @JvmStatic fun runProgressRings(enabled: Boolean, triggerJSON: String, minutes: Long, date: String, hour: Long, minute: Long, rangToday: Boolean): Boolean = missing()
    @JvmStatic fun locationAllows(where: String, placeJSON: String, distanceM: Double, known: Boolean): Boolean = missing()
    @JvmStatic fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = missing()
    @JvmStatic fun parseCoordinates(text: String): String = missing()
    @JvmStatic fun mathProblem(level: Long, seed: Long): String = missing()
    @JvmStatic fun rngNext(seed: Long, count: Long): String = missing()
    @JvmStatic fun dayMark(question: String, day: String): String = missing()
    @JvmStatic fun dayOnTrack(questions: String, day: String): Boolean = missing()
    @JvmStatic fun loggedDays(results: String, days: String): String = missing()
    @JvmStatic fun score(questions: String, results: String, days: String): Double = missing()
    @JvmStatic fun averageScore(scores: String): Double = missing()
    @JvmStatic fun timingDays(results: String, days: String): String = missing()
    @JvmStatic fun median(values: String): Long = missing()
    @JvmStatic fun groupSort(checkins: String, how: String): String = missing()
    @JvmStatic fun groupByCategory(checkins: String, order: String): String = missing()
    @JvmStatic fun groupKey(category: String): String = missing()
    @JvmStatic fun groupCategories(checkins: String): String = missing()
    @JvmStatic fun groupMove(shown: String, from: Long, to: Long): String = missing()
    @JvmStatic fun groupReorderWithin(all: String, group: String, from: Long, to: Long): String = missing()
    @JvmStatic fun groupAllFolded(groups: String, folded: String): Boolean = missing()
    @JvmStatic fun runStep(config: String, state: String, tick: Boolean, t: Long, total: Long): String = missing()
    @JvmStatic fun runCadence(config: String, state: String, now: Long): Double = missing()
    @JvmStatic fun normalizeCheckin(checkin: String): String = missing()
    @JvmStatic fun trialSchema(): String = missing()
    @JvmStatic fun databaseTrial(s: Sql): String = missing()
    @JvmStatic fun databaseTrialFail(s: Sql): Unit = missing()
    @JvmStatic fun benchEcho(payload: String): String = missing()
    @JvmStatic fun benchEchoNanos(payload: String): Long = missing()
    @JvmStatic fun benchQuery(s: Sql, table: String): Long = missing()
    @JvmStatic fun run(s: Sql, request: String): String = missing()
}

/** A stand-in for gomobile's interface for the app's database connection (see GoSql). */
interface Sql {
    fun query(sql: String, args: String): String
    fun exec(sql: String, args: String): Long
    fun batch(stmts: String): Long
    fun threadID(): Long
}

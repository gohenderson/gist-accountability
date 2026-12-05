package dev.gist.checkin

/**
 * Gist's Go core (shared/core/gistcore), as the Kotlin core sees it. Gist is moving its rules
 * there one piece at a time; until a piece has matched this Kotlin core for a release, both
 * exist and [GoCore.pick] decides which one answers. The app provides the Go side ([go]),
 * backed by gomobile's `gistcore.Gistcore`, when the build has it.
 */
interface GoCoreCalls {
    /** Days: the day a check-in ringing at [hour] on [date] is about. */
    fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean): String

    /** Days: the [n] days up to [today], most recent first. */
    fun lastDays(n: Int, today: String): List<String>

    // Connections' keys, codes and previews (LinkCrypto, LinkInvite(s), Handshake, ConnectPreview).
    // Stand-ins in tests only override what they need.
    fun newKeyPair(): Pair<String, String> = missing()
    /** Throws unless [private] is the private key for [public]. */
    fun checkKeyPair(public: String, private: String): Unit = missing()
    fun sharedKey(myPrivate: String, theirPublic: String, linkId: String): ByteArray = missing()
    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray = missing()
    fun pairCode(keyA: String, keyB: String): String = missing()
    fun seal(key: ByteArray, label: String, plain: ByteArray): ByteArray = missing()
    fun open(key: ByteArray, label: String, sealed: ByteArray): ByteArray? = missing()
    fun fingerprint(publicKey: String): ByteArray = missing()
    fun newToken(): ByteArray = missing()
    fun joinProof(token: ByteArray, scope: String, side: String, publicKey: String, joinedAt: Long): String = missing()
    fun base32(bytes: ByteArray): String = missing()
    fun unbase32(text: String): ByteArray? = missing()
    fun inviteCode(kind: Char, fingerprint: ByteArray, token: ByteArray): String = missing()
    fun parseInvite(text: String): LinkInvite? = missing()
    fun answerFile(deviceId: String): String = missing()
    fun encodePreview(preview: ConnectPreview): String = missing()
    fun decodePreview(text: String): ConnectPreview? = missing()
    fun sealPreview(token: ByteArray, encoded: String): ByteArray = missing()
    fun openPreview(token: ByteArray, sealed: ByteArray): ConnectPreview? = missing()
    fun declineMark(token: ByteArray): ByteArray = missing()

    // Automatic connection codes and names (EasyConnect), Gist folder names (GistFolder), ids (Ids).
    fun easyCodeQr(code: EasyConnect.Code): String = missing()
    fun parseEasyCode(text: String): EasyConnect.Code? = missing()
    fun deviceId(raw: String): String? = missing()
    fun easyTag(token: ByteArray): String = missing()
    fun devicesFolderId(groupId: String): String = missing()
    fun linkFolderId(linkId: String): String = missing()
    fun setupId(tag: String): String = missing()
    fun devicesLabel(profileName: String): String = missing()
    fun folderCode(id: String, length: Int): String = missing()
    fun safeName(name: String): String = missing()
    fun folderName(id: String, profileName: String, taken: List<String>): String = missing()
    fun newId(): String = missing()

    // Repeat rules, alarm plans and triggers (Repeat, AlarmPlan, Trigger), in the phone's zone.
    fun repeatMatches(repeat: Repeat, date: java.time.LocalDate): Boolean = missing()
    fun occurrences(c: Checkin, now: java.time.ZonedDateTime, count: Int): List<Occurrence> = missing()
    fun nextTrigger(hour: Int, minute: Int, now: java.time.ZonedDateTime): Long = missing()
    fun nearestTime(c: Checkin, at: java.time.LocalTime): AlarmTime = missing()
    fun inWindow(t: Trigger, now: java.time.LocalTime): Boolean = missing()
    fun conditionsHold(t: Trigger, now: java.time.LocalDateTime, rangToday: Boolean): Boolean = missing()
    fun placeEventRings(c: Checkin, t: Trigger, entering: Boolean, now: java.time.LocalDateTime, rangToday: Boolean): Boolean = missing()
    fun runEventRings(c: Checkin, t: Trigger, finishedMinutes: Int?, now: java.time.LocalDateTime, rangToday: Boolean): Boolean = missing()
    fun runProgressRings(c: Checkin, t: Trigger, minutes: Int, now: java.time.LocalDateTime, rangToday: Boolean): Boolean = missing()
    fun locationAllows(where: String, place: Place?, distanceM: Double?): Boolean = missing()
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = missing()
    fun parseCoordinates(text: String): Pair<Double, Double>? = missing()

    // Maths problems (MathGen), stats and scores (Stats, Score, Timing), grouping (Grouping), runs (RunDetector).
    fun mathProblem(level: Int, seed: Long): MathGen.Problem = missing()
    fun dayMark(q: Question, day: Map<String, SlotResult>): Mark = missing()
    fun loggedDays(results: Map<String, Map<String, SlotResult>>, days: List<String>): List<String> = missing()
    fun dayOnTrack(questions: List<Question>, day: Map<String, SlotResult>): Boolean = missing()
    fun score(questions: List<Question>, results: Map<String, Map<String, SlotResult>>, days: List<String>): Double? = missing()
    fun average(scores: List<Double?>): Double? = missing()
    fun timingDays(results: Map<String, Map<String, SlotResult>>, days: List<String>): List<Timing.Day> = missing()
    fun median(values: List<Int>): Int? = missing()
    /** Positions in [checkins], sorted [how]; [next] and [score] by position. */
    fun groupSort(checkins: List<Checkin>, how: String, next: Map<Int, Long?>, score: Map<Int, Double?>): List<Int> = missing()
    /** (heading, positions in [checkins]). */
    fun groupByCategory(checkins: List<Checkin>, order: List<String>): List<Pair<String, List<Int>>> = missing()
    fun groupKey(category: String): String = missing()
    fun groupMove(shown: List<String>, from: Int, to: Int): List<String> = missing()
    fun groupCategories(checkins: List<Checkin>): List<String> = missing()
    fun groupReorderWithin(all: List<String>, group: List<String>, from: Int, to: Int): List<String> = missing()
    fun groupAllFolded(groups: Set<String>, folded: Set<String>): Boolean = missing()
    fun runStep(config: RunDetector.Config, state: RunDetector.State, tick: Boolean, t: Long, total: Long): Pair<RunDetector.State, RunDetector.Event?> = missing()
    fun runCadence(config: RunDetector.Config, state: RunDetector.State, now: Long): Double = missing()

    // A check-in's stored form (Store.parseCheckin, Store.checkinJson).
    /** A stored check-in (any form) in its canonical form. */
    fun normalizeCheckin(json: String): String = missing()

    // Calls on the database (G2 on: shared/core commands): {"call", "args"} → the answer, both
    // JSON, run through [tx], the transaction the caller opened. Throws on an error (the caller
    // undoes what it wrote).
    fun run(tx: SqlTx, request: String): String = missing()
}

private fun missing(): Nothing = throw UnsupportedOperationException("Not in this Go core")

object GoCore {
    /** Which core answers a piece. */
    enum class Use {
        /** The Kotlin core only. */
        KOTLIN,

        /** The Go core only (the Kotlin core if this build has no Go core). */
        GO,

        /** Both: the Kotlin core's answer is used, and any difference is reported. */
        BOTH,
    }

    /** A difference between the two cores, for Diagnostics. */
    data class Difference(val piece: String, val input: String, val kotlin: String, val go: String)

    /** Pieces in the Go core, by name. */
    const val DAYS = "days"
    const val LINKS = "links"
    const val CODES = "codes"
    const val TIME = "time"
    const val NUMBERS = "numbers"
    const val MODELS = "models"
    const val COMMENTS = "comments"
    const val RESULTS = "results"
    const val CHECKINS = "checkins"
    const val SETTINGS = "settings"
    const val PROFILES = "profiles"
    const val BACKUP = "backup"

    /** The Go core, when this build has it (set by the app at start). */
    @Volatile var go: GoCoreCalls? = null

    /** Which core answers each piece (set by the app at start); pieces not listed use [default]. */
    @Volatile var uses: Map<String, Use> = emptyMap()

    @Volatile var default: Use = Use.KOTLIN

    /** Where differences go (the app keeps the last few for Diagnostics). */
    @Volatile var onDifference: (Difference) -> Unit = {}

    fun useFor(piece: String): Use = uses[piece] ?: default

    /**
     * [kotlin]'s or [go]'s answer for [piece], as [useFor] says. With [Use.BOTH], both run and
     * Kotlin's answer is used; a different answer or a failure in Go is reported with [input]
     * (a short description of the arguments, never a secret). A failure in Go with [Use.GO]
     * falls back to Kotlin. Byte arrays compare by content and are reported by a hash; with
     * [secret], other answers aren't reported at all.
     */
    fun <T> pick(piece: String, input: () -> String, kotlin: () -> T, secret: Boolean = false, go: (GoCoreCalls) -> T): T =
        pickChecked(piece, input, kotlin, go, secret) { g, k ->
            val r = go(g)
            if (same(r, k)) null else show(r, secret)
        }

    /**
     * [pick] for an answer that can't be compared because it's random (a new key, a sealed
     * file): with [Use.BOTH], [check] looks at Kotlin's answer with the Go core and says what's
     * wrong with it, or null.
     */
    fun <T> pickChecked(piece: String, input: () -> String, kotlin: () -> T, go: (GoCoreCalls) -> T,
                        secret: Boolean = false, check: (GoCoreCalls, T) -> String?): T {
        val g = this.go ?: return kotlin()
        return when (useFor(piece)) {
            Use.KOTLIN -> kotlin()
            Use.GO -> try {
                go(g)
            } catch (e: Exception) {
                report(piece, input, "(not compared)", "failed: ${e.message}")
                kotlin()
            }
            Use.BOTH -> {
                val k = kotlin()
                val problem = try {
                    check(g, k)
                } catch (e: Exception) {
                    "failed: ${e.message}"
                }
                if (problem != null) report(piece, input, show(k, secret), problem)
                k
            }
        }
    }

    /**
     * [pick] for a call that writes the database, inside [tx] (the caller's transaction). With
     * [Use.GO] the Go core writes, in a savepoint undone if it fails (then Kotlin writes). With
     * [Use.BOTH] the Go core writes first, in a savepoint; [snapshot] reads the rows it touched,
     * the savepoint is undone, then Kotlin writes and [snapshot] reads them again: a different
     * answer or different rows are reported, and only Kotlin's writes are kept.
     */
    fun <T> pickWrite(piece: String, tx: SqlTx, input: () -> String, snapshot: (SqlTx) -> String,
                      kotlin: () -> T, go: (GoCoreCalls) -> T): T {
        val g = this.go ?: return kotlin()
        return when (useFor(piece)) {
            Use.KOTLIN -> kotlin()
            Use.GO -> {
                tx.exec("SAVEPOINT gocore")
                try {
                    go(g).also { tx.exec("RELEASE gocore") }
                } catch (e: Exception) {
                    tx.exec("ROLLBACK TO gocore")
                    tx.exec("RELEASE gocore")
                    report(piece, input, "(not compared)", "failed: ${e.message}")
                    kotlin()
                }
            }
            Use.BOTH -> {
                tx.exec("SAVEPOINT gocore")
                val gone: Result<Pair<T, String>> = try {
                    val r = go(g)
                    Result.success(r to snapshot(tx))
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    tx.exec("ROLLBACK TO gocore")
                    tx.exec("RELEASE gocore")
                }
                val k = kotlin()
                val problem = gone.fold({ (r, rows) ->
                    val kRows = snapshot(tx)
                    when {
                        !same(r, k) -> show(r)
                        rows != kRows -> "same answer, rows differ:\n$rows\nKotlin's:\n$kRows"
                        else -> null
                    }
                }, { "failed: ${it.message}" })
                if (problem != null) report(piece, input, show(k), problem)
                k
            }
        }
    }

    /** Equal answers: byte arrays by content. */
    fun same(a: Any?, b: Any?): Boolean = if (a is ByteArray && b is ByteArray) a.contentEquals(b) else a == b

    /** An answer for Diagnostics: byte arrays as their size and a hash, secrets not at all. */
    fun show(x: Any?, secret: Boolean = false): String = when {
        x is ByteArray -> "${x.size} bytes #" + java.security.MessageDigest.getInstance("SHA-256").digest(x)
            .take(4).joinToString("") { "%02x".format(it) }
        secret -> "(secret)"
        else -> x.toString()
    }

    private fun report(piece: String, input: () -> String, kotlin: String, go: String) {
        try {
            onDifference(Difference(piece, input(), kotlin, go))
        } catch (e: Exception) {
            // Reporting never breaks the answer.
        }
    }
}

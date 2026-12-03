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
}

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
     * (a short description of the arguments). A failure in Go with [Use.GO] falls back to Kotlin.
     */
    fun <T> pick(piece: String, input: () -> String, kotlin: () -> T, go: (GoCoreCalls) -> T): T {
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
                val r = try {
                    Result.success(go(g))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (r.isFailure) report(piece, input, k.toString(), "failed: ${r.exceptionOrNull()?.message}")
                else if (r.getOrNull() != k) report(piece, input, k.toString(), r.getOrNull().toString())
                k
            }
        }
    }

    private fun report(piece: String, input: () -> String, kotlin: String, go: String) {
        try {
            onDifference(Difference(piece, input(), kotlin, go))
        } catch (e: Exception) {
            // Reporting never breaks the answer.
        }
    }
}

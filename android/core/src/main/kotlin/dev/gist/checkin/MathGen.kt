package dev.gist.checkin

import kotlin.random.Random

/**
 * Wake-up math problems. Answers are always positive whole numbers. A problem comes from a seed
 * through Gist's generator ([Rng], SplitMix64), so every core makes the same problem from the
 * same seed (shared/core/vectors/numbers.json).
 */
object MathGen {
    data class Problem(val text: String, val answer: Long)
    data class Level(val name: String, val example: String)

    val LEVELS = listOf(
        Level("Easy", "47 + 38"),
        Level("Medium", "47 × 6 + 23"),
        Level("Hard", "47 × 38 + 512"),
        Level("Very hard", "347 × 38 + 47 × 26"),
    )

    fun levelName(level: Int): String = LEVELS[(level - 1).coerceIn(0, LEVELS.size - 1)].name

    /** SplitMix64 (Steele, Lea and Flood, 2014), version 1 of Gist's generator. */
    class Rng(seed: Long) {
        private var state = seed

        fun next(): Long {
            state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
            return z xor (z ushr 31)
        }

        /** [lo]..[hi], both included: lo plus the next 64 bits (unsigned) modulo the range's size. */
        fun between(lo: Long, hi: Long): Long = lo + (next().toULong() % (hi - lo + 1).toULong()).toLong()
    }

    /** A problem at [level] from [rnd] (it draws the seed). */
    fun make(level: Int, rnd: Random = Random.Default): Problem = make(level, rnd.nextLong())

    /** The problem at [level] from [seed]. */
    fun make(level: Int, seed: Long): Problem =
        GoCore.pick(GoCore.NUMBERS, { "mathProblem $level $seed" }, { makeKotlin(level, seed) }) { it.mathProblem(level, seed) }

    private fun makeKotlin(level: Int, seed: Long): Problem {
        val r = Rng(seed)
        fun r(lo: Long, hi: Long) = r.between(lo, hi)
        return when (level) {
            1 -> {
                val a = r(10, 99); val b = r(10, 99)
                Problem("$a + $b", a + b)
            }
            2 -> {
                val a = r(10, 99); val b = r(3, 9); val c = r(10, 99)
                Problem("$a × $b + $c", a * b + c)
            }
            3 -> {
                val a = r(11, 99); val b = r(11, 99); val c = r(100, 999)
                Problem("$a × $b + $c", a * b + c)
            }
            else -> {
                val a = r(101, 999); val b = r(11, 99); val c = r(11, 99); val d = r(11, 99)
                Problem("$a × $b + $c × $d", a * b + c * d)
            }
        }
    }
}

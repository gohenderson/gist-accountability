package dev.gist.checkin

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Choosing between the Kotlin and Go cores ([GoCore.pick]), with a stand-in Go core. */
class GoCoreTest {
    private val differences = mutableListOf<GoCore.Difference>()

    /** A Go core that answers [day] and [days], or fails. */
    private class FakeGo(var day: String = "", var days: List<String> = emptyList(), var fail: Boolean = false) : GoCoreCalls {
        var calls = 0
        override fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean): String {
            calls++
            if (fail) throw IllegalStateException("boom")
            return day
        }

        override fun lastDays(n: Int, today: String): List<String> {
            calls++
            if (fail) throw IllegalStateException("boom")
            return days
        }
    }

    private fun install(go: GoCoreCalls?, use: GoCore.Use) {
        GoCore.go = go
        GoCore.default = use
        GoCore.uses = emptyMap()
        GoCore.onDifference = { differences += it }
    }

    @After fun reset() {
        GoCore.go = null
        GoCore.default = GoCore.Use.KOTLIN
        GoCore.uses = emptyMap()
        GoCore.onDifference = {}
    }

    private val nine = LocalDateTime.of(2026, 12, 2, 9, 0)

    @Test fun withoutAGoCoreKotlinAnswers() {
        install(null, GoCore.Use.GO)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertTrue(differences.isEmpty())
    }

    @Test fun kotlinDoesntCallGo() {
        val go = FakeGo(day = "1999-01-01")
        install(go, GoCore.Use.KOTLIN)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertEquals(0, go.calls)
    }

    @Test fun goAnswersWhenChosen() {
        install(FakeGo(day = "2026-12-02", days = listOf("x")), GoCore.Use.GO)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertEquals(listOf("x"), Days.lastN(3, LocalDate.of(2026, 12, 2)))
    }

    @Test fun aFailingGoFallsBackToKotlinAndIsReported() {
        install(FakeGo(fail = true), GoCore.Use.GO)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertEquals(1, differences.size)
        assertTrue(differences[0].go.startsWith("failed"))
    }

    @Test fun bothUsesKotlinAndReportsADifference() {
        install(FakeGo(day = "2026-12-01"), GoCore.Use.BOTH)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertEquals(listOf(GoCore.Difference(GoCore.DAYS, "forAlarm 2026-12-02 9 false", "2026-12-02", "2026-12-01")), differences)
    }

    @Test fun bothReportsNothingWhenTheyAgree() {
        val go = FakeGo(day = "2026-12-02", days = listOf("2026-12-02", "2026-12-01"))
        install(go, GoCore.Use.BOTH)
        Days.forAlarmNow(false, nine)
        Days.lastN(2, LocalDate.of(2026, 12, 2))
        assertEquals(2, go.calls)
        assertTrue(differences.isEmpty())
    }

    @Test fun bothReportsAFailureAndStillAnswers() {
        install(FakeGo(fail = true), GoCore.Use.BOTH)
        assertEquals(listOf("2026-12-02"), Days.lastN(1, LocalDate.of(2026, 12, 2)))
        assertEquals(1, differences.size)
    }

    @Test fun aPieceCanOverrideTheDefault() {
        val go = FakeGo(day = "1999-01-01")
        install(go, GoCore.Use.GO)
        GoCore.uses = mapOf(GoCore.DAYS to GoCore.Use.KOTLIN)
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
        assertEquals(0, go.calls)
    }

    @Test fun aFailingReporterDoesntBreakTheAnswer() {
        install(FakeGo(day = "x"), GoCore.Use.BOTH)
        GoCore.onDifference = { throw IllegalStateException("no") }
        assertEquals("2026-12-02", Days.forAlarmNow(false, nine))
    }

    @Test fun bytesCompareByContentAndAreReportedByAHash() {
        val go = object : GoCoreCalls by FakeGo() {
            override fun fingerprint(publicKey: String) =
                java.security.MessageDigest.getInstance("SHA-256").digest(publicKey.toByteArray()).copyOf(LinkInvites.FINGERPRINT)
        }
        install(go, GoCore.Use.BOTH)
        LinkInvites.fingerprint("key")
        assertTrue(differences.isEmpty())
        GoCore.go = object : GoCoreCalls by FakeGo() {
            override fun fingerprint(publicKey: String) = ByteArray(10)
        }
        LinkInvites.fingerprint("key")
        assertTrue(differences.single().go.startsWith("10 bytes #"))
    }

    @Test fun secretsArentReported() {
        install(object : GoCoreCalls by FakeGo() {
            override fun base32(bytes: ByteArray) = "WRONG"
        }, GoCore.Use.BOTH)
        assertEquals("MY", LinkInvites.base32(byteArrayOf(0x66)))
        assertEquals("(secret)", differences.single().kotlin)
        assertEquals("(secret)", differences.single().go)
    }

    @Test fun randomAnswersAreCheckedNotCompared() {
        var checked = 0
        install(object : GoCoreCalls by FakeGo() {
            override fun checkKeyPair(public: String, private: String) {
                checked++
            }
            override fun open(key: ByteArray, label: String, sealed: ByteArray) = null
        }, GoCore.Use.BOTH)
        LinkCrypto.newKeyPair()
        assertEquals(1, checked)
        assertTrue(differences.isEmpty())
        LinkCrypto.seal(ByteArray(32), "x", "hi".toByteArray())
        assertEquals("doesn't open Kotlin's", differences.single().go)
    }

    @Test fun aMissingGoCallFallsBackToKotlin() {
        install(FakeGo(), GoCore.Use.GO)
        assertEquals("MY", LinkInvites.base32(byteArrayOf(0x66)))
        assertTrue(differences.single().go.startsWith("failed"))
    }
}

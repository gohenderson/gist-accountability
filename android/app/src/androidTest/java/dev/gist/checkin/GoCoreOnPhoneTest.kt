package dev.gist.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import gistcore.Gistcore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Gist's Go core on the phone: gomobile's library loads and answers the shared test files
 * (shared/core/vectors), and debug builds run it beside the Kotlin core with no differences.
 */
@RunWith(AndroidJUnit4::class)
class GoCoreOnPhoneTest {
    private val ctx get() = TestEnv.ctx

    @Before fun needsGo() {
        assumeTrue("This build has no Go core", GoCoreOnPhone.inBuild(ctx))
        GoCoreLog.clear(ctx)
    }

    @After fun tearDown() {
        GoCoreLog.clear(ctx)
    }

    /** From the test APK's assets (shared/core/vectors), not the app's. */
    private fun vectors(name: String) =
        JSONObject(TestEnv.instrumentation.context.assets.open(name).bufferedReader().readText())

    @Test fun theGoCoreLoadsAndHasAVersion() {
        assertEquals("3", Gistcore.version())
    }

    @Test fun debugBuildsCompareBothCores() {
        assertTrue(GoCore.go is GoCoreOnPhone)
        assertEquals(GoCore.Use.BOTH, GoCore.default)
    }

    @Test fun daysMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("days.json")
        val forAlarm = v.getJSONArray("forAlarm")
        for (i in 0 until forAlarm.length()) {
            val c = forAlarm.getJSONObject(i)
            assertEquals(c.toString(), c.getString("day"),
                go.dayForAlarm(c.getString("date"), c.getInt("hour"), c.getBoolean("aboutYesterday")))
        }
        val last = v.getJSONArray("last")
        for (i in 0 until last.length()) {
            val c = last.getJSONObject(i)
            val want = c.getJSONArray("days").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals(c.toString(), want, go.lastDays(c.getInt("n"), c.getString("today")))
        }
    }

    @Test fun aBadDayIsAnErrorNotACrash() {
        val e = runCatching { Gistcore.dayForAlarm("not a day", 9, false) }.exceptionOrNull()
        assertTrue(e is Exception)
    }

    @Test fun daysThroughBothCoresLeaveNoDifferences() {
        Days.lastN(40)
        Days.lastN(3, LocalDate.of(2028, 3, 1))
        Days.forAlarmNow(true)
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
        assertTrue(GoCoreLog.lastLoad(ctx) != null || GoCoreLog.loadedMs != null)
    }

    @Test fun aDifferenceIsKeptForDiagnostics() {
        val before = GoCore.go
        try {
            GoCore.go = object : GoCoreCalls {
                override fun dayForAlarm(date: String, hour: Int, aboutYesterday: Boolean) = "1999-01-01"
                override fun lastDays(n: Int, today: String) = emptyList<String>()
            }
            Days.forAlarm("2026-12-02", 9, false)
            Days.forAlarmNow(false)
            val d = GoCoreLog.differences(ctx).single()
            assertEquals(GoCore.DAYS, d.getString("piece"))
            assertEquals(Gistcore.version(), d.getString("core"))
            assertTrue(d.getString("app").isNotEmpty())
            assertEquals("1999-01-01", d.getString("go"))
        } finally {
            GoCore.go = before
            GoCoreLog.clear(ctx)
        }
    }

    @Test fun onlyTheLastFewDifferencesAreKept() {
        repeat(GoCoreLog.KEEP + 3) { GoCoreLog.difference(ctx, GoCore.Difference("days", "$it", "a", "b")) }
        val kept = GoCoreLog.differences(ctx)
        assertEquals(GoCoreLog.KEEP, kept.size)
        assertEquals("${GoCoreLog.KEEP + 2}", kept[0].getString("input"))
        GoCoreLog.clear(ctx)
    }

    @Test fun alarmTimingIsKept() {
        AlarmTiming.received()
        AlarmTiming.sounded(ctx)
        val e = GoCoreLog.alarms(ctx).first()
        assertTrue(e.getLong("ms") >= 0)
        assertTrue(AlarmTiming.describe(e).contains(" ms"))
        AlarmTiming.sounded(ctx) // once per alarm
        assertEquals(1, GoCoreLog.alarms(ctx).size)
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hex(b: ByteArray?) = b?.joinToString("") { "%02x".format(it) }
    private fun cases(v: JSONObject, name: String) = v.getJSONArray(name).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    private fun preview(o: JSONObject?): ConnectPreview? = o?.let {
        val s = it.getJSONArray("sample")
        ConnectPreview(if (it.isNull("name")) null else it.getString("name"), if (it.isNull("device")) null else it.getString("device"),
            (0 until s.length()).map { i -> s.getString(i) }, it.getInt("count"))
    }

    /** The Go core as built for Android gives the shared file's answers (shared/core/vectors/links.json). */
    @Test fun linksMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("links.json")
        cases(v, "hkdf").forEach {
            assertEquals(it.getString("outHex"), hex(go.hkdf(unhex(it.getString("secretHex")), unhex(it.getString("saltHex")),
                unhex(it.getString("infoHex")), it.getInt("length"))))
        }
        cases(v, "pairCode").forEach { assertEquals(it.getString("code"), go.pairCode(it.getString("a"), it.getString("b"))) }
        cases(v, "base32").forEach { assertEquals(it.getString("text"), go.base32(unhex(it.getString("hex")))) }
        cases(v, "unbase32").forEach {
            assertEquals(it.getString("text"), if (it.isNull("hex")) null else it.getString("hex"), hex(go.unbase32(it.getString("text"))))
        }
        cases(v, "fingerprint").forEach { assertEquals(it.getString("hex"), hex(go.fingerprint(it.getString("publicKey")))) }
        cases(v, "inviteCode").forEach {
            assertEquals(it.getString("code"), go.inviteCode(it.getString("kind")[0], unhex(it.getString("fingerprintHex")), unhex(it.getString("tokenHex"))))
        }
        cases(v, "parseInvite").forEach {
            val want = it.optJSONObject("invite")?.let { w ->
                LinkInvite(w.getString("kind")[0], unhex(w.getString("fingerprintHex")), unhex(w.getString("tokenHex")))
            }
            assertEquals(it.getString("text"), want, go.parseInvite(it.getString("text")))
        }
        cases(v, "proof").forEach {
            assertEquals(it.getString("proof"), go.joinProof(unhex(it.getString("tokenHex")), it.getString("scope"), it.getString("side"),
                it.getString("publicKey"), it.getLong("joinedAt")))
        }
        cases(v, "open").forEach {
            val got = go.open(unhex(it.getString("keyHex")), it.getString("label"), android.util.Base64.decode(it.getString("sealedBase64"), 0))
            assertEquals(if (it.isNull("plain")) null else it.getString("plain"), got?.let { b -> String(b) })
        }
        cases(v, "answerFile").forEach { assertEquals(it.getString("file"), go.answerFile(it.getString("deviceId"))) }
        cases(v, "decodePreview").forEach {
            assertEquals(it.getString("text"), preview(it.optJSONObject("preview")), go.decodePreview(it.getString("text")))
        }
        cases(v, "openPreview").forEach {
            assertEquals(preview(it.optJSONObject("preview")), go.openPreview(unhex(it.getString("tokenHex")), it.getString("sealed").toByteArray()))
        }
        cases(v, "declineMark").forEach {
            assertEquals(it.getString("mark"), String(go.declineMark(unhex(it.getString("tokenHex")))))
        }
    }

    /** Keys and sealed files made by either core work in the other. */
    @Test fun keysAndFilesCrossBetweenTheCores() {
        val go = GoCoreOnPhone(ctx)
        val before = GoCore.default
        try {
            GoCore.default = GoCore.Use.KOTLIN
            val k = LinkCrypto.newKeyPair()
            val g = go.newKeyPair()
            go.checkKeyPair(k.first, k.second)
            val fromKotlin = LinkCrypto.sharedKey(k.second, g.first, "l1")
            val fromGo = go.sharedKey(g.second, k.first, "l1")
            assertEquals(hex(fromKotlin), hex(fromGo))
            assertEquals("hi", String(go.open(fromKotlin, "a/b", LinkCrypto.seal(fromKotlin, "a/b", "hi".toByteArray()))!!))
            assertEquals("yo", String(LinkCrypto.open(fromGo, "a/b", go.seal(fromGo, "a/b", "yo".toByteArray()))!!))
            val p = ConnectPreview("Alex", "Pixel", listOf("Walk ✓", "a/b <c>"), 2)
            assertEquals(p, ConnectPreview.decode(go.encodePreview(p)))
            assertEquals(p, go.decodePreview(p.encode()))
            val token = go.newToken()
            assertEquals(p, Handshake.open(token, go.sealPreview(token, p.encode())))
            assertEquals(p, go.openPreview(token, Handshake.seal(token, p)))
        } finally {
            GoCore.default = before
        }
    }

    /** Connecting runs through both cores in debug builds without differences. */
    @Test fun linksThroughBothCoresLeaveNoDifferences() {
        val a = LinkCrypto.newKeyPair()
        val b = LinkCrypto.newKeyPair()
        val key = LinkCrypto.sharedKey(a.second, b.first, "link1")
        LinkCrypto.open(key, "x", LinkCrypto.seal(key, "x", "z".toByteArray()))
        LinkCrypto.code(a.first, b.first)
        val inv = LinkInvite('c', LinkInvites.fingerprint(a.first), LinkInvites.newToken())
        LinkInvite.parse(inv.qr)
        LinkInvites.proof(inv.token, "link1", "sideb", b.first, 1L)
        Handshake.open(inv.token, Handshake.seal(inv.token, ConnectPreview("A", "B", listOf("c"), 1)))
        Handshake.declineMark(inv.token)
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
    }
}

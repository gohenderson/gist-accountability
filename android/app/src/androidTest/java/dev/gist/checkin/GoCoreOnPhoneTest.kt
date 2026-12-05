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
        assertEquals("10", Gistcore.version())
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

    private fun easyCode(o: JSONObject) = EasyConnect.Code(
        LinkInvite(o.getString("kind")[0], unhex(o.getString("fingerprintHex")), unhex(o.getString("tokenHex"))),
        o.getString("deviceId"), o.getString("folderId"), if (o.isNull("name")) null else o.getString("name"))

    /** The Go core as built for Android gives the shared file's answers (shared/core/vectors/codes.json). */
    @Test fun codesMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("codes.json")
        cases(v, "qr").forEach { assertEquals(it.getString("qr"), go.easyCodeQr(easyCode(it.getJSONObject("code")))) }
        cases(v, "parseCode").forEach {
            val want = it.optJSONObject("code")?.let { c -> easyCode(c) }
            assertEquals(it.getString("text"), want, go.parseEasyCode(it.getString("text")))
        }
        cases(v, "deviceId").forEach {
            assertEquals(it.getString("raw"), if (it.isNull("id")) null else it.getString("id"), go.deviceId(it.getString("raw")))
        }
        cases(v, "tag").forEach { assertEquals(it.getString("tag"), go.easyTag(unhex(it.getString("tokenHex")))) }
        cases(v, "folderId").forEach { assertEquals(it.getString("folderId"), go.devicesFolderId(it.getString("id"))) }
        cases(v, "linkFolderId").forEach { assertEquals(it.getString("folderId"), go.linkFolderId(it.getString("id"))) }
        cases(v, "setupId").forEach { assertEquals(it.getString("setupId"), go.setupId(it.getString("tag"))) }
        cases(v, "devicesLabel").forEach { assertEquals(it.getString("label"), go.devicesLabel(it.getString("profile"))) }
        cases(v, "folderCode").forEach { assertEquals(it.getString("code"), go.folderCode(it.getString("id"), it.getInt("length"))) }
        cases(v, "safeName").forEach { assertEquals(it.getString("name"), it.getString("safe"), go.safeName(it.getString("name"))) }
        cases(v, "folderName").forEach {
            val taken = it.getJSONArray("taken").let { a -> (0 until a.length()).map { i -> a.getString(i) } }
            assertEquals(it.getString("folder"), go.folderName(it.getString("id"), it.getString("name"), taken))
        }
        assertTrue(Ids.ID.matches(go.newId()))
    }

    /** Making an automatic connection's code and the Gist folder's names run through both cores without differences. */
    @Test fun codesThroughBothCoresLeaveNoDifferences() {
        val inv = LinkInvite('c', LinkInvites.fingerprint("k"), LinkInvites.newToken())
        val id = "MFZWI3D-BONSGYC-YLTMRWG-C43ENR5-QXGZDMM-FZWI3DP-BONSGYY-LTMRWAD"
        val code = EasyConnect.Code(inv, id, EasyConnect.linkFolderId("link1"), "Zoë 🙂")
        EasyConnect.Code.parse(code.qr)
        EasyConnect.setupId(EasyConnect.tag(inv.token))
        EasyConnect.folderId("group1")
        EasyConnect.devicesLabel("Personal")
        GistFolder.nameFor("p1", "Work: mine", listOf("Other - abcd"))
        Ids.newId()
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
    }

    private fun timeCheckin(p: JSONObject): Checkin {
        val a = p.getJSONArray("times")
        val times = (0 until a.length()).map { i ->
            a.getJSONObject(i).let { t -> AlarmTime(t.getInt("hour"), t.getInt("minute"), t.optJSONObject("days")?.let { Repeat.fromJson(it) }) }
        }
        return Checkin("c1", "Test", times = times, repeat = Repeat.fromJson(p.optJSONObject("repeat")), aboutYesterday = p.optBoolean("aboutYesterday"))
    }

    /** The Go core as built for Android gives the shared file's answers (shared/core/vectors/time.json). */
    @Test fun timeMatchesTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("time.json")
        val zones = v.getJSONObject("zones")
        cases(v, "resolve").forEach {
            assertEquals(it.toString(), it.getLong("at"), Gistcore.zoneResolve(zones.getJSONObject(it.getString("zone")).toString(),
                it.getString("date"), it.getLong("hour"), it.getLong("minute")))
        }
        cases(v, "offsets").forEach {
            assertEquals(it.toString(), it.getLong("offset"), Gistcore.zoneOffset(zones.getJSONObject(it.getString("zone")).toString(), it.getLong("at")))
        }
        cases(v, "repeat").forEach {
            assertEquals(it.toString(), it.getBoolean("matches"), go.repeatMatches(Repeat.fromJson(it.optJSONObject("rule")), LocalDate.parse(it.getString("date"))))
        }
        cases(v, "plans").forEach {
            val c = timeCheckin(it.getJSONObject("plan"))
            val now = java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.getLong("now")), java.time.ZoneId.of(it.getString("zone")))
            val want = it.getJSONArray("occurrences").let { a ->
                (0 until a.length()).map { i -> a.getJSONObject(i).let { o -> Occurrence(c.times[o.getInt("time")], o.getLong("at"), o.getString("day")) } }
            }
            assertEquals(it.getString("about"), want, go.occurrences(c, now, it.getInt("count")))
        }
        cases(v, "nextTrigger").forEach {
            val now = java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.getLong("now")), java.time.ZoneId.of(it.getString("zone")))
            assertEquals(it.toString(), it.getLong("at"), go.nextTrigger(it.getInt("hour"), it.getInt("minute"), now))
        }
        val triggers = v.getJSONObject("triggers")
        cases(v, "events").forEach {
            val t = Trigger.fromJson(triggers.getJSONObject(it.getString("trigger")))
            val c = Checkin("c1", "Test", events = listOf(t))
            val now = LocalDate.parse(it.getString("date")).atTime(it.getInt("hour"), it.getInt("minute"))
            val r = it.getBoolean("rangToday")
            assertEquals(it.toString(), it.getBoolean("conditions"), go.conditionsHold(t, now, r))
            assertEquals(it.toString(), it.getBoolean("arrive"), go.placeEventRings(c, t, true, now, r))
            assertEquals(it.toString(), it.getBoolean("runEnd15"), go.runEventRings(c, t, 15, now, r))
            assertEquals(it.toString(), it.getBoolean("runFor30"), go.runProgressRings(c, t, 30, now, r))
        }
        cases(v, "location").forEach {
            val d = if (it.isNull("distanceM")) null else it.getDouble("distanceM")
            assertEquals(it.toString(), it.getBoolean("allows"), go.locationAllows(it.getString("where"), Place.fromJson(it.optJSONObject("place")), d))
        }
        cases(v, "coordinates").forEach {
            val want = it.optJSONArray("coordinates")?.let { a -> a.getDouble(0) to a.getDouble(1) }
            assertEquals(it.getString("text"), want, go.parseCoordinates(it.getString("text")))
        }
    }

    /**
     * Every zone on this phone, over the next two years: the Go core, given the phone's own
     * offsets (TimeContext), agrees with java.time on every offset change and on local times
     * around it (gaps move forward, repeated times are their first).
     */
    @Test fun everyZoneAgreesWithJavaTime() {
        val now = java.time.Instant.now()
        val end = now.plusSeconds(2L * 366 * 86_400)
        var checked = 0
        for (id in java.time.ZoneId.getAvailableZoneIds().sorted()) {
            val zone = java.time.ZoneId.of(id)
            val json = TimeContext.json(zone, now, end)
            val rules = zone.rules
            var t = rules.nextTransition(now)
            while (t != null && t.instant.isBefore(end)) {
                val ms = t.instant.toEpochMilli()
                for (at in listOf(ms - 1, ms)) {
                    assertEquals("$id offset at $at", rules.getOffset(java.time.Instant.ofEpochMilli(at)).totalSeconds.toLong(), Gistcore.zoneOffset(json, at))
                }
                val wall = t.dateTimeBefore
                for (minutes in listOf(-1L, 0L, 1L, 15L, 29L, 30L, 31L, 59L, 60L, 61L)) {
                    val local = wall.plusMinutes(minutes)
                    val want = java.time.ZonedDateTime.of(local, zone).toInstant().toEpochMilli()
                    assertEquals("$id $local", want, Gistcore.zoneResolve(json, local.toLocalDate().toString(), local.hour.toLong(), local.minute.toLong()))
                    checked++
                }
                t = rules.nextTransition(t.instant)
            }
            val noon = java.time.LocalDate.now(zone).plusDays(100).atTime(12, 0)
            assertEquals("$id noon", java.time.ZonedDateTime.of(noon, zone).toInstant().toEpochMilli(),
                Gistcore.zoneResolve(json, noon.toLocalDate().toString(), 12, 0))
        }
        assertTrue("no zone changes were checked", checked > 1000)
    }

    /** Scheduling and triggers run through both cores in debug builds without differences. */
    @Test fun timeThroughBothCoresLeaveNoDifferences() {
        val home = Place("Home", 40.7128, -74.006)
        val c = Checkin("c1", "Test", times = listOf(AlarmTime(2, 30), AlarmTime(7, 0, Repeat.weekly(setOf(1, 3, 5)))),
            repeat = Repeat.monthly(setOf(31, Repeat.LAST_DAY)),
            events = listOf(Trigger(Trigger.ARRIVE, place = home, windowStart = AlarmTime(22, 0), windowEnd = AlarmTime(2, 0))))
        for (zone in listOf("America/New_York", "Australia/Lord_Howe", "Asia/Kolkata")) {
            AlarmPlan.occurrences(c, java.time.ZonedDateTime.now(java.time.ZoneId.of(zone)))
            AlarmPlan.nextTriggerMillis(2, 30, java.time.ZonedDateTime.now(java.time.ZoneId.of(zone)))
        }
        AlarmPlan.nearestTime(c)
        val now = java.time.LocalDateTime.now()
        Trigger.placeEventRings(c, c.events[0], true, now, false)
        Trigger.runEventRings(c, Trigger(Trigger.RUN_END, minRunMinutes = 20), 25, now, false)
        Trigger.runProgressRings(c, Trigger(Trigger.RUN_FOR, minRunMinutes = 30), 31, now, true)
        Trigger.locationAllows(Trigger.AT, home, 150.0)
        home.contains(40.7129, -74.006)
        Place.parseCoordinates("40.7128, -74.0060")
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
    }

    /** The Go core as built for Android gives the shared file's answers (shared/core/vectors/numbers.json). */
    @Test fun numbersMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("numbers.json")
        cases(v, "rng").forEach {
            val want = it.getJSONArray("next")
            val got = org.json.JSONArray(Gistcore.rngNext(it.getLong("seed"), want.length().toLong()))
            for (i in 0 until want.length()) assertEquals(it.toString(), want.getLong(i), got.getString(i).toLong())
        }
        cases(v, "problems").forEach {
            val p = it.getJSONObject("problem")
            assertEquals(it.toString(), MathGen.Problem(p.getString("text"), p.getLong("answer")), go.mathProblem(it.getInt("level"), it.getLong("seed")))
        }
        val s = v.getJSONObject("stats")
        val questions = cases(s, "questions").map { Question(it.getString("id"), "", it.getBoolean("yesIsGood"), it.getString("type")) }
        val r = s.getJSONObject("results")
        val results = r.keys().asSequence().toList().associateWith { d ->
            r.getJSONObject(d).let { day ->
                day.keys().asSequence().toList().associateWith { t ->
                    day.getJSONObject(t).let { o ->
                        SlotResult(o.getString("status"), o.getJSONObject("answers").let { a -> a.keys().asSequence().toList().associateWith { k -> a.getBoolean(k) } },
                            values = o.getJSONObject("values").let { a -> a.keys().asSequence().toList().associateWith { k -> a.getString(k) } },
                            took = o.optJSONObject("took")?.let { tk -> Took(if (tk.isNull("start")) null else tk.getInt("start"), tk.getInt("steps")) })
                    }
                }
            }
        }
        val days = s.getJSONArray("days").let { a -> (0 until a.length()).map { a.getString(it) } }
        cases(s, "marks").forEach {
            assertEquals(it.toString(), Mark.valueOf(it.getString("mark")),
                go.dayMark(questions.first { q -> q.id == it.getString("question") }, results.getValue(it.getString("day"))))
        }
        assertEquals(s.getJSONArray("logged").let { a -> (0 until a.length()).map { a.getString(it) } }, go.loggedDays(results, days))
        cases(s, "scores").forEach {
            val d = it.getJSONArray("days").let { a -> (0 until a.length()).map { i -> a.getString(i) } }
            assertEquals(it.toString(), if (it.isNull("score")) null else it.getDouble("score"),
                go.score(if (it.has("questions")) emptyList() else questions, results, d))
        }
        val g = v.getJSONObject("grouping")
        val items = cases(g, "items")
        val checkins = items.map { Checkin(it.getString("id"), it.getString("name"), category = it.getString("category")) }
        val next = items.indices.associateWith { i -> items[i].let { if (it.isNull("next")) null else it.getLong("next") } }
        val score = items.indices.associateWith { i -> items[i].let { if (it.isNull("score")) null else it.getDouble("score") } }
        cases(g, "sorts").forEach {
            assertEquals(it.toString(), it.getJSONArray("ids").let { a -> (0 until a.length()).map { i -> a.getString(i) } },
                go.groupSort(checkins, it.getString("how"), next, score).map { i -> checkins[i].id })
        }
        cases(g, "keys").forEach { assertEquals(it.toString(), it.getString("key"), go.groupKey(it.getString("category"))) }
        cases(v, "runs").forEach { run ->
            var state = RunDetector.State()
            val config = RunDetector().config
            var started = 0
            cases(run, "inputs").forEach { input ->
                val (next2, e) = if (input.has("steps")) input.getJSONArray("steps").let { st -> go.runStep(config, state, false, st.getLong(0), st.getLong(1)) }
                else go.runStep(config, state, true, input.getLong("tick"), 0)
                state = next2
                if (e != null) started++
            }
            assertEquals(run.getString("about"), run.getJSONArray("events").length(), started)
            assertEquals(run.getString("about"), RunDetector.State.fromJson(run.getJSONObject("final")), state)
        }
    }

    /** Problems, scores, grouping and a run go through both cores in debug builds without differences. */
    @Test fun numbersThroughBothCoresLeaveNoDifferences() {
        repeat(20) { MathGen.make(1 + it % 4) }
        val q = Question("q1", "Walked?", yesIsGood = true)
        val c = Checkin("c1", "Walk", category = "Health", steps = listOf(StepConfig("s1", Steps.QUESTIONS, questions = listOf(q))))
        val results = mapOf("2026-03-09" to mapOf("07:00" to SlotResult(SlotResult.ANSWERED, mapOf("q1" to true), took = Took(30, 90))))
        val days = listOf("2026-03-09", "2026-03-08")
        Score.of(c, results, days)
        Score.average(listOf(0.5, null, 1.0))
        Stats.dayMark(q, results.getValue("2026-03-09"))
        Timing.median(Timing.days(results, days).map { it.steps })
        val list = listOf(c, Checkin("c2", "read", category = "health "), Checkin("c3", "Émile"))
        Grouping.sort(list, Grouping.SORT_NAME, { null }, { null })
        Grouping.byCategory(list, listOf("other"))
        Grouping.categories(list)
        Grouping.moveGroup(listOf("Health", "Other"), 0, 1)
        Grouping.reorderWithin(listOf("c1", "c2", "c3"), listOf("c1", "c3"), 0, 1)
        val d = RunDetector()
        var t = 0L
        var total = 1000L
        repeat(150) { t += 1000; total += 3; d.steps(t, total) }
        d.tick(t + 15_000)
        d.cadence(t)
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
    }

    /** The Go core as built for Android reads every stored form as the shared file says (shared/core/vectors/models.json). */
    @Test fun modelsMatchTheSharedFile() {
        val go = GoCoreOnPhone(ctx)
        val v = vectors("models.json")
        cases(v, "cases").forEach {
            val text = it.getJSONObject("input").toString()
            val got = JSONObject(go.normalizeCheckin(text))
            assertTrue("${it.getString("about")}: $got", JsonTrees.same(got, it.getJSONObject("canonical"), text))
        }
        cases(v, "errors").forEach {
            assertTrue(it.getString("about"), runCatching { go.normalizeCheckin(it.get("input").toString()) }.isFailure)
        }
    }

    /** Check-ins of every kind go through both cores' reading and writing without differences. */
    @Test fun checkinsThroughBothCoresLeaveNoDifferences() {
        val home = Place("Home", 40.7128, -74.006)
        val all = listOf(
            Checkin("c1", "Wake up", times = listOf(AlarmTime(6, 30), AlarmTime(7, 0, Repeat.weekly(setOf(6, 7)), Trigger.AT, home)),
                steps = listOf(Steps.math(3, 2), StepConfig("s2", Steps.QUESTIONS, questions = listOf(Question("q1", "Slept well?", true),
                    Question("q2", "Weight", type = Question.NUMBER)))), category = "Health", commitment = Checkin.SOFT, snoozeMinutes = 15),
            Checkin("t1", "Dentist", task = true, enabled = false, backlogAt = 1_700_000_000_000, description = "Call first",
                timeCommitment = "hour", sharedWith = setOf("lk2", "lk1"), assignee = "me", updatedAt = 1_700_000_000_001),
            Checkin("n1", "Notes", note = true, times = emptyList()),
            Checkin("r1", "Run", times = emptyList(), events = listOf(Trigger(Trigger.RUN_FOR, minRunMinutes = 30),
                Trigger(Trigger.ARRIVE, place = home, windowStart = AlarmTime(22, 0), windowEnd = AlarmTime(2, 0)))),
        )
        for (c in all) {
            val json = Store.checkinJson(c)
            assertEquals(c.copy(steps = c.steps), Store.parseCheckin(JSONObject(json.toString())))
        }
        assertEquals(emptyList<JSONObject>(), GoCoreLog.differences(ctx))
    }
}

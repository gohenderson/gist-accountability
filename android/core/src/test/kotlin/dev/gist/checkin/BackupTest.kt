package dev.gist.checkin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Backup files on the JVM: the shared samples (shared/backups, which the iPhone app's tests
 * import too), round trips, choosing what to export, and each way of importing. Media and alarms
 * are in memory ([FakeMedia], [FakeAlarms]); the emulator's BackupTest does a round trip with
 * real photo and video files and real alarms, and the dialogs.
 */
class BackupTest {
    class FakeMedia : MediaFiles {
        val photos = HashMap<String, MutableMap<Int, ByteArray>>()
        val videos = HashMap<String, ByteArray>()
        val voices = HashMap<String, ByteArray>()
        override fun photos(checkinId: String): List<ByteArray> = photos[checkinId].orEmpty().toSortedMap().values.toList()
        override fun video(checkinId: String): ByteArray? = videos[checkinId]
        override fun voice(checkinId: String): ByteArray? = voices[checkinId]
        override fun putPhoto(checkinId: String, index: Int, bytes: ByteArray) {
            photos.getOrPut(checkinId) { mutableMapOf() }[index] = bytes
        }
        override fun putVideo(checkinId: String, bytes: ByteArray) {
            videos[checkinId] = bytes
        }
        override fun putVoice(checkinId: String, bytes: ByteArray) {
            voices[checkinId] = bytes
        }
        override fun delete(checkinId: String) {
            photos.remove(checkinId)
            videos.remove(checkinId)
            voices.remove(checkinId)
        }
    }

    class FakeAlarms : Alarms {
        val scheduled = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        override fun schedule(c: Checkin) {
            scheduled += c.id
        }
        override fun cancel(checkinId: String) {
            cancelled += checkinId
        }
    }

    /** One phone: its database, media and alarms. */
    private class Phone(name: String = "Alex") {
        val clock = TestClock(1_800_000_000_000) // after the samples' times, as a real restore is
        val db = GistDb(JdbcSql.open())
        val store = Store(db, "", clock)
        val comments = Comments(db, "", { name }, clock)
        val media = FakeMedia()
        val alarms = FakeAlarms()
        val backup = Backup(store, comments, media, alarms, clock)

        init {
            store.checkins = emptyList()
        }
    }

    private var phone = Phone()
    private val store get() = phone.store
    private val backup get() = phone.backup

    private fun sample(name: String): String = File("../../shared/backups/$name").readText()

    private fun all(contents: Backup.Contents, mode: Backup.Mode = Backup.Mode.NEW, history: Boolean = true) =
        contents.checkins.map { Backup.ImportChoice(it.id, mode, history) }

    private val q = Question("soda", "Soda?")

    private fun checkin(id: String, name: String = id, questions: List<Question> = emptyList()) = Checkin(
        id = id, name = name, times = listOf(AlarmTime(12, 0)),
        steps = if (questions.isEmpty()) emptyList() else listOf(StepConfig("q", Steps.QUESTIONS, questions = questions)),
    )

    // ------------------------------------------------------------ the shared samples

    @Test
    fun everyFeatureImports() {
        val contents = backup.parse(sample("every-feature.yaml"))
        backup.import(contents, all(contents))
        assertEquals(listOf("wake01", "gym01", "run01"), store.checkins.map { it.id })
        assertEquals("their alarms are set", listOf("wake01", "gym01", "run01"), phone.alarms.scheduled)

        // Times with their own days, a monthly time with a place condition.
        val wake = store.checkin("wake01")!!
        assertEquals(listOf("04:00", "04:45", "09:00"), wake.times.map { it.toString() })
        assertEquals(Repeat(Repeat.WEEKLY, setOf(2)), wake.times[0].days)
        assertEquals(Repeat(Repeat.WEEKLY, setOf(1, 3, 4, 5, 6, 7)), wake.times[1].days)
        assertEquals(Repeat(Repeat.MONTHLY, setOf(1, 15, Repeat.LAST_DAY)), wake.times[2].days)
        assertEquals(Trigger.AT, wake.times[2].where)
        assertEquals("Home", wake.times[2].place!!.name)
        assertEquals(200, wake.times[2].place!!.radiusM)
        // Every kind of step, in order.
        assertEquals(listOf(Steps.MATH, Steps.SCAN, Steps.QUESTIONS), wake.steps.map { it.kind })
        assertEquals(10, wake.steps[0].mathCount)
        assertEquals(4, wake.steps[0].mathLevel)
        assertEquals("GIST-SINK-0001", wake.steps[1].scanCode)
        assertEquals("Bathroom sink", wake.steps[1].scanLabel)
        assertEquals(listOf("soda", "water", "weight", "note"), wake.questions.map { it.id })
        assertFalse(wake.questions[0].yesIsGood)
        assertTrue(wake.questions[1].yesIsGood)
        assertEquals(listOf(Question.YES_NO, Question.YES_NO, Question.NUMBER, Question.TEXT), wake.questions.map { it.type })
        assertEquals("Future you says thanks", wake.background.caption)
        assertEquals("Morning routine", wake.category)
        assertTrue(wake.counted)

        // A soft check-in set off by arriving somewhere, in a time window.
        val gym = store.checkin("gym01")!!
        assertTrue(gym.soft)
        assertEquals(15, gym.snoozeMinutes)
        assertTrue(gym.times.isEmpty())
        val arrive = gym.events.single()
        assertEquals(Trigger.ARRIVE, arrive.kind)
        assertEquals("Gym", arrive.place!!.name)
        assertEquals(Repeat(Repeat.WEEKLY, setOf(1, 3, 5)), arrive.days)
        assertEquals("05:00", arrive.windowStart.toString())
        assertEquals("10:00", arrive.windowEnd.toString())

        // A voice line partway into a run.
        val run = store.checkin("run01")!!
        assertTrue(run.voice)
        assertFalse(run.enabled)
        assertEquals("Is that Forrest Gump?", run.voiceText)
        assertFalse(run.voiceHeadphonesOnly)
        val runFor = run.events.single()
        assertEquals(Trigger.RUN_FOR, runFor.kind)
        assertEquals(60, runFor.minRunMinutes)
        assertFalse(runFor.oncePerDay)

        // History: each status, and a soft result kept out of the stats.
        val answered = store.results("2026-11-08", "wake01")["04:45"]!!
        assertEquals(SlotResult.ANSWERED, answered.status)
        assertEquals(mapOf("soda" to false, "water" to true), answered.answers)
        assertEquals(mapOf("weight" to "182.4", "note" to "Slept well"), answered.values)
        // Typed questions: answered is on track, left empty is off track.
        val weight = wake.questions[2]
        assertEquals(Mark.ON_TRACK, Stats.dayMark(weight, store.results("2026-11-08", "wake01")))
        assertEquals(mapOf("weight" to "", "note" to ""), store.results("2026-11-11", "wake01")["04:45"]!!.values)
        assertEquals(Mark.OFF_TRACK, Stats.dayMark(weight, store.results("2026-11-11", "wake01")))
        assertEquals(SlotResult.RANG, store.results("2026-11-09", "wake01")["04:45"]!!.status)
        assertEquals(SlotResult.SKIPPED, store.results("2026-11-10", "wake01")["04:00"]!!.status)
        val dismissed = store.results("2026-11-08", "gym01")["07:12"]!!
        assertEquals(SlotResult.DISMISSED, dismissed.status)
        assertTrue(dismissed.soft)
        assertTrue("soft: no stats", store.allResults("gym01").isEmpty())
        assertNull(store.checkin("missing"))
    }

    @Test
    fun everyFeatureSurvivesARoundTrip() {
        // Import the sample, export it again, and import that on another phone: nothing is lost.
        val first = backup.parse(sample("every-feature.yaml"))
        backup.import(first, all(first))
        val before = store.checkins
        val exported = backup.export()
        phone = Phone()
        val again = backup.parse(exported)
        backup.import(again, all(again))
        assertEquals(before, store.checkins)
        assertEquals(first.days, again.days)
    }

    @Test
    fun tasksAndNotesImport() {
        val notes = backup.parse(sample("notes.yaml"))
        backup.import(notes, all(notes))
        val rules = store.checkin("note01")!!
        assertTrue(rules.isNote)
        assertFalse(rules.isTask)
        assertTrue(Store.onTab(rules, Store.TAB_NOTES))
        assertEquals("- Low heat. Never high heat.\n- One dryer sheet.", rules.description)
        assertEquals("note01", store.checkin("wash01")!!.seeNote)

        phone = Phone()
        val contents = backup.parse(sample("tasks.yaml"))
        backup.import(contents, all(contents))
        assertEquals(listOf("plan01", "call01", "shed01", "milk01"), store.checkins.map { it.id })

        val plan = store.checkin("plan01")!!
        assertEquals(Steps.PICK_TASKS, plan.steps.first().kind)
        assertEquals(3, plan.steps.first().pickCount)
        assertEquals("Look at the backlog.\nPick what fits today.", plan.description)
        assertEquals("minutes", plan.timeCommitment)

        val call = store.checkin("call01")!!
        assertTrue(call.isTask && call.enabled && call.quiet)
        assertEquals(Repeat.once(LocalDate.of(2026, 11, 24)), call.times.first().days)
        assertEquals("hour", call.timeCommitment)

        assertEquals(listOf("shed01"), store.backlog.map { it.id })
        assertEquals(1763850000000L, store.checkin("shed01")!!.backlogAt) // a restored time is kept
        assertEquals(1763900000000L, store.checkin("milk01")!!.doneAt)

        val timed = store.result("2026-11-22", "plan01", "07:30")!!
        assertEquals(1763793000000L, timed.rangAt)
        assertEquals(Took(70, 185), timed.took)
        assertEquals(Took(null, 120), store.result("2026-11-23", "plan01", "07:30")!!.took)
        val days = Timing.days(store.allResults("plan01"), listOf("2026-11-23", "2026-11-22", "2026-11-21"))
        assertEquals("Getting started 1m 10s · doing it 2m 32s", Timing.line(days))
    }

    @Test
    fun notesAndCommentsSurviveARoundTripAsVersion6() {
        val comments = phone.comments
        val file = backup.parse(sample("notes.yaml"))
        assertEquals(2, file.commentCount("wash01"))
        backup.import(file, all(file))
        val thread = comments.on("wash01")
        assertEquals(listOf("Use the gentle cycle", "Will do"), thread.map { it.text })
        assertEquals(listOf(false, true), thread.map { it.mine })
        assertEquals(listOf("Jess", "Alex"), thread.map { it.authorName })
        assertTrue(thread[1].updatedAt > thread[1].at)
        assertEquals("brought back, not new", 0, comments.unread("wash01"))

        val exported = backup.export()
        assertTrue(exported.contains("version: 6"))
        val again = backup.parse(exported)
        assertEquals(2, again.commentCount("wash01"))
        assertEquals("note01", again.checkins.first { it.id == "wash01" }.seeNote)
        // Without history, no comments either.
        val bare = backup.parse(backup.export(listOf(Backup.ExportChoice("wash01", false))))
        assertEquals(0, bare.commentCount("wash01"))

        // As copies: the task points to the note's copy, and its comments come along under new ids.
        val written = backup.import(again, all(again, Backup.Mode.COPY))
        val noteCopy = written.first { it.isNote }
        val taskCopy = written.first { !it.isNote }
        assertTrue(noteCopy.id != "note01")
        assertEquals(noteCopy.id, taskCopy.seeNote)
        assertEquals(noteCopy.id, store.checkin(taskCopy.id)!!.seeNote)
        assertEquals(listOf("Use the gentle cycle", "Will do"), comments.on(taskCopy.id).map { it.text })
        assertTrue(comments.on(taskCopy.id).map { it.id }.intersect(thread.map { it.id }.toSet()).isEmpty())
        assertEquals("the original's are left alone", 2, comments.on("wash01").size)
    }

    @Test
    fun tasksSurviveARoundTripAsVersion5() {
        val first = backup.parse(sample("tasks.yaml"))
        backup.import(first, all(first))
        val before = store.checkins
        val exported = backup.export()
        assertTrue(exported.contains("version: 5"))
        phone = Phone()
        val again = backup.parse(exported)
        backup.import(again, all(again))
        assertEquals(before, store.checkins)
    }

    @Test
    fun plainCheckinsAreWrittenAsVersion4() {
        store.checkins = listOf(checkin("a"))
        assertTrue(backup.export().contains("version: 4"))
    }

    // ------------------------------------------------------------ media, choices and modes

    @Test
    fun aRoundTripCarriesPhotosVideoVoiceAndHistory() {
        val photo0 = byteArrayOf(1, 2, 3)
        val photo1 = byteArrayOf(4, 5)
        val video = ByteArray(5000) { it.toByte() }
        val clip = byteArrayOf(9, 9, 9)
        val slideshow = checkin("wake", "Starting the Day", listOf(q)).copy(
            soundUri = Checkin.SILENT, repeat = Repeat.weekly(Repeat.WEEKDAYS),
            background = Background(Background.SLIDESHOW, intervalSec = 5, caption = "Up and at 'em"),
        )
        val withVideo = checkin("vid", "Video").copy(background = Background(Background.VIDEO, caption = "Go"))
        val voice = checkin("say", "Say").copy(commitment = Checkin.VOICE, voiceSource = Checkin.VOICE_CLIP)
        val missing = checkin("gone", "No photos left").copy(background = Background(Background.PHOTO))
        store.checkins = listOf(slideshow, withVideo, voice, missing)
        store.saveAnswers("2026-11-06", "wake", "12:00", mapOf("soda" to true))
        phone.media.putPhoto("wake", 0, photo0)
        phone.media.putPhoto("wake", 1, photo1)
        phone.media.putVideo("vid", video)
        phone.media.putVoice("say", clip)
        phone.media.putVideo("wake", byteArrayOf(7)) // not what its background shows: left out

        val text = backup.export()
        assertTrue("YAML with a comment header", text.startsWith("# Gist backup"))
        assertTrue("block-style YAML", text.contains("\nformat: gist-backup\n"))

        phone = Phone()
        val contents = backup.parse(text)
        backup.import(contents, all(contents))
        assertEquals(listOf(slideshow, withVideo, voice), store.checkins.take(3))
        assertEquals("a background without its media is off", Background.NONE, store.checkin("gone")!!.background.kind)
        assertEquals(mapOf("soda" to true), store.entry("2026-11-06"))
        assertEquals(2, phone.media.photos("wake").size)
        assertArrayEquals(photo1, phone.media.photos("wake")[1])
        assertNull(phone.media.video("wake"))
        assertArrayEquals(video, phone.media.video("vid")!!)
        assertArrayEquals(clip, phone.media.voice("say")!!)
        assertEquals(listOf("wake", "vid", "say", "gone"), phone.alarms.scheduled)
    }

    @Test
    fun exportOnlyTheChosenCheckinsAndHistory() {
        store.checkins = listOf(checkin("a", "A", listOf(q)), checkin("b", "B", listOf(q)), checkin("c", "C"))
        store.saveAnswers("2026-11-05", "a", "12:00", mapOf("soda" to false))
        store.saveAnswers("2026-11-05", "b", "12:00", mapOf("soda" to true))
        val contents = backup.parse(backup.export(listOf(Backup.ExportChoice("a", true), Backup.ExportChoice("b", false))))
        assertEquals(listOf("a", "b"), contents.checkins.map { it.id })
        assertEquals(1, contents.historyDays("a"))
        assertEquals(0, contents.historyDays("b"))
    }

    /** This phone has "Wake" with a day of history; the file has a changed "Wake" with another day. */
    private fun conflict(): Backup.Contents {
        val mine = checkin("wake", "Wake", listOf(q)).copy(times = listOf(AlarmTime(6, 0)))
        store.checkins = listOf(mine.copy(times = listOf(AlarmTime(7, 30)), steps = listOf(Steps.math(2)) + mine.steps))
        store.saveAnswers("2026-11-07", "wake", "07:30", mapOf("soda" to false))
        val text = backup.export()
        // This phone's version.
        phone = Phone()
        store.checkins = listOf(mine)
        store.saveAnswers("2026-11-06", "wake", "06:00", mapOf("soda" to true))
        return backup.parse(text)
    }

    private fun days(id: String) = store.allResults(id).keys.toList()

    @Test
    fun updateTakesTheSettingsAndMergesHistory() {
        val contents = conflict()
        backup.import(contents, all(contents, Backup.Mode.UPDATE, history = true))
        val c = store.checkins.single()
        assertEquals(listOf(AlarmTime(7, 30)), c.times)
        assertEquals(2, c.steps.first().mathCount)
        assertEquals(listOf("2026-11-06", "2026-11-07"), days("wake"))
        assertEquals("its old alarms are cancelled, its new ones set", listOf("wake"), phone.alarms.cancelled)
        assertEquals(listOf("wake"), phone.alarms.scheduled)
    }

    @Test
    fun updateWithoutHistoryKeepsYours() {
        val contents = conflict()
        backup.import(contents, all(contents, Backup.Mode.UPDATE, history = false))
        assertEquals(listOf(AlarmTime(7, 30)), store.checkins.single().times)
        assertEquals(listOf("2026-11-06"), days("wake"))
    }

    @Test
    fun replaceSwapsHistoryToo() {
        val contents = conflict()
        backup.import(contents, all(contents, Backup.Mode.REPLACE, history = true))
        assertEquals(listOf("2026-11-07"), days("wake"))
        val again = conflict()
        backup.import(again, all(again, Backup.Mode.REPLACE, history = false))
        assertEquals(emptyList<String>(), days("wake"))
        assertEquals(listOf(AlarmTime(7, 30)), store.checkins.single().times)
    }

    @Test
    fun copyKeepsYoursAndAddsTheFilesSeparately() {
        val contents = conflict()
        backup.import(contents, all(contents, Backup.Mode.COPY, history = true))
        val list = store.checkins
        assertEquals(listOf("Wake", "Wake (imported)"), list.map { it.name })
        assertEquals(listOf(AlarmTime(6, 0)), list[0].times)
        assertEquals(listOf("2026-11-06"), days("wake"))
        assertTrue("new id", list[1].id != "wake")
        assertEquals(listOf("2026-11-07"), days(list[1].id))
        // Another copy gets the next name.
        backup.import(contents, all(contents, Backup.Mode.COPY, history = false))
        assertEquals("Wake (imported 2)", store.checkins.last().name)
    }

    @Test
    fun aMatchIsTheSameIdElseTheSameName() {
        val mine = listOf(checkin("a", "Walk"), checkin("b", "Read"))
        assertEquals("a", Backup.match(mine, checkin("a", "Something else"))!!.id)
        assertEquals("b", Backup.match(mine, checkin("z", "read"))!!.id)
        assertNull(Backup.match(mine, checkin("z", "Swim")))
    }

    @Test
    fun checkinsNotChosenAreLeftAlone() {
        val contents = conflict()
        backup.import(contents, emptyList())
        assertEquals(listOf(AlarmTime(6, 0)), store.checkins.single().times)
        assertEquals(listOf("2026-11-06"), days("wake"))
        assertTrue(phone.alarms.scheduled.isEmpty())
    }

    @Test
    fun handEditedYamlImports() {
        val yaml = """
            # edited by hand
            format: gist-backup
            version: 3
            checkins:
              - id: walk
                name: Walk
                times: ["08:15", "18:00"]
                repeat: {kind: weekly, days: [6, 7]}
                enabled: True
                steps:
                  - kind: questions
                    questions:
                      - {id: walked, text: Did you walk?, yesIsGood: true}
                  - {kind: math, mathCount: 5, mathLevel: 4}
                  - {kind: math, mathCount: 5, mathLevel: 4}
        """.trimIndent()
        val contents = backup.parse(yaml)
        backup.import(contents, all(contents))
        val c = store.checkin("walk")!!
        assertEquals(listOf(AlarmTime(8, 15), AlarmTime(18, 0)), c.times)
        assertEquals(Repeat.weekly(Repeat.WEEKENDS), c.repeat)
        assertEquals("Did you walk?", c.questions.single().text)
        assertEquals(listOf(Steps.QUESTIONS, Steps.MATH, Steps.MATH), c.steps.map { it.kind })
    }

    @Test
    fun badFilesAreRejectedWithoutChangingAnything() {
        val keep = checkin("keep", "Keep me")
        store.checkins = listOf(keep)
        for (bad in listOf("not a backup at all", "format: something-else", "format: gist-backup\nversion: 2",
            "format: gist-backup\nversion: 99\ncheckins: []", "format: gist-backup\nversion: 3\ncheckins: [{name: no id}]",
            "{unclosed: [", "format: gist-backup\nversion: 3\ncheckins: [{id: a}, {id: a}]",
            "format: gist-backup\nversion: 3\ncheckins: []\nmedia: {a: {video: 'not base64!'}}")) {
            try {
                backup.parse(bad)
                fail("should reject: $bad")
            } catch (e: IllegalArgumentException) {
                assertTrue("message should explain: ${e.message}", !e.message.isNullOrBlank())
            }
        }
        assertEquals(listOf(keep), store.checkins)
    }
}

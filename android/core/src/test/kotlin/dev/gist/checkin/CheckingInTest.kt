package dev.gist.checkin

import dev.gist.checkin.CheckingIn.MathResult
import dev.gist.checkin.CheckingIn.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Doing a check-in, on the JVM: which steps it has, math, scanning (and "Can't scan?"),
 * questions, picking today's tasks, how long it took, and what's logged at the end, ringing,
 * early, on a test ring and fixing a past day. The emulator's tests drive the alarm screen.
 */
class CheckingInTest {
    private val clock = TestClock(1_800_000_000_000)
    private val db = GistDb(JdbcSql.open())
    private val store = Store(db, "", clock)
    private val day = "2027-01-15"

    private val yes = Question("q1", "Exercised?", yesIsGood = true)
    private val no = Question("q2", "Snacked?", yesIsGood = false)
    private val weight = Question("w", "Weight", type = Question.NUMBER)
    private val note = Question("n", "Note", type = Question.TEXT)

    private fun checkin(id: String = "c", vararg steps: StepConfig, task: Boolean = false, commitment: String = Checkin.STRICT) =
        Checkin(id = id, name = id, times = listOf(AlarmTime(12, 0)), enabled = true, task = task,
            commitment = commitment, steps = steps.toList())

    private fun math(count: Int = 2, level: Int = 1) = StepConfig("m", Steps.MATH, mathCount = count, mathLevel = level)
    private fun scan(code: String = "SINK") = StepConfig("s", Steps.SCAN, scanCode = code, scanLabel = "Bathroom sink")
    private fun questions(vararg qs: Question) = StepConfig("q", Steps.QUESTIONS, questions = qs.toList())
    private fun pick(count: Int) = StepConfig("p", Steps.PICK_TASKS, pickCount = count)

    /** [c] ringing: it rang at [rangAt] and is waiting. */
    private fun ringing(c: Checkin, practice: Boolean = false, rangAt: Long = clock.now()): CheckingIn {
        store.checkins = store.checkins.filter { it.id != c.id } + c
        val p = Pending(c.id, day, "12:00", practice)
        if (!practice) store.markRang(day, c.id, "12:00", rangAt)
        store.addPending(p)
        return CheckingIn.of(store, p, clock = clock, rnd = Random(1))!!
    }

    /** Solves the math problem on screen. */
    private fun CheckingIn.solve() = answer(problem().answer.toString())

    @Test
    fun theStepsAreTheCheckinsInOrderOrJustDismiss() {
        val all = ringing(checkin("c", math(), scan(), questions(yes)))
        assertEquals(listOf(Step.Math(2, 1), Step.Scan("SINK", "Bathroom sink"), Step.Survey(listOf(yes))), all.steps)
        assertTrue(all.forced)
        assertFalse(all.early)
        assertEquals(listOf(Step.Dismiss), ringing(checkin("plain")).steps)
        // Steps not set up yet are left out.
        assertEquals(listOf(Step.Dismiss), ringing(checkin("empty", StepConfig("x", Steps.SCAN))).steps)
    }

    @Test
    fun aPickStepIsLeftOutWithEnoughTasksActive() {
        store.checkins = listOf(Library.task("t1").copy(enabled = true), Library.task("t2").copy(enabled = true))
        assertEquals(listOf(Step.Dismiss), ringing(checkin("c", pick(2))).steps)
        assertEquals(listOf(Step.PickTasks(3)), ringing(checkin("d", pick(3))).steps)
    }

    @Test
    fun mathTakesEachProblemRightAndAWrongAnswerGetsANewOne() {
        val run = ringing(checkin("c", math(count = 2), questions(yes)))
        val first = run.problem()
        assertEquals("the same until answered", first, run.problem())
        assertEquals(MathResult.EMPTY, run.answer("  "))
        assertEquals(MathResult.WRONG, run.answer((first.answer + 1).toString()))
        assertEquals(0, run.solved)
        assertEquals(MathResult.NEXT_PROBLEM, run.solve())
        assertEquals(1, run.solved)
        assertEquals(MathResult.STEP_DONE, run.answer(" ${run.problem().answer} "))
        assertEquals(Step.Survey(listOf(yes)), run.step)
        assertEquals("a new step starts at none", 0, run.solved)
    }

    @Test
    fun aScanTakesTheRegisteredCodeOrHardMathInstead() {
        val run = ringing(checkin("c", scan("SINK"), math()))
        assertFalse(run.scanned("KITCHEN"))
        assertEquals(0, run.stepIndex)
        assertTrue(run.scanned("SINK"))
        assertEquals(1, run.stepIndex)

        val stuck = ringing(checkin("d", scan("SINK")))
        stuck.useScanFallback()
        assertEquals(Step.Math(CheckingIn.FALLBACK_PROBLEMS, 4), stuck.step)
        assertEquals(setOf(0), stuck.fallbacks)
        // The screen rebuilt: back where it was.
        val again = ringing(checkin("d", scan("SINK")))
        again.restore(index = 5, solvedHere = 2, fellBack = listOf(0))
        assertEquals(0, again.stepIndex)
        assertEquals(2, again.solved)
        assertEquals(Step.Math(CheckingIn.FALLBACK_PROBLEMS, 4), again.step)
    }

    @Test
    fun questionsMustAllBeAnsweredAndANumberMustBeOne() {
        val run = ringing(checkin("c", questions(yes, no, weight, note)))
        val qs = listOf(yes, no, weight, note)
        assertEquals(CheckingIn.SurveyState(left = 2, badNumber = false), run.survey(qs))
        run.answers["q1"] = true
        run.answers["q2"] = true
        assertTrue("typed ones are optional", run.survey(qs).canSubmit)
        run.values["w"] = "eighty"
        assertEquals(CheckingIn.SurveyState(left = 0, badNumber = true), run.survey(qs))
        assertFalse(run.survey(qs).canSubmit)
        run.values["w"] = " 1,50 "
        run.values["n"] = "   "
        assertEquals("exercised and a weight: 2 on track", 2, run.submit(qs))
        val r = store.result(day, "c", "12:00")!!
        assertEquals(SlotResult.ANSWERED, r.status)
        assertEquals(mapOf("q1" to true, "q2" to true), r.answers)
        assertEquals("cleaned; empty kept as asked", mapOf("w" to "1.5", "n" to ""), r.values)
        assertNull(run.step)
    }

    @Test
    fun howLongItTookFromTheRingAndFromStarting() {
        val rang = clock.now()
        val run = ringing(checkin("c", questions(yes)), rangAt = rang)
        clock.advance(90_000)
        run.begin()
        clock.advance(30_000)
        run.begin() // only the first counts
        clock.advance(15_000)
        run.answers["q1"] = true
        run.submit(listOf(yes))
        assertEquals(Took(90, 45), store.result(day, "c", "12:00")!!.took)
    }

    @Test
    fun softTestAndHistoryCheckinsDontTime() {
        assertNull(ringing(checkin("s", commitment = Checkin.SOFT)).took())
        assertNull(ringing(checkin("t"), practice = true).took())
        store.checkins = listOf(checkin("h", questions(yes)))
        val editing = CheckingIn.of(store, Pending("h", day, "12:00"), clock = clock)!!
        assertTrue(editing.editing)
        assertNull(editing.took())
    }

    @Test
    fun withoutQuestionsItsLoggedDoneAtTheEnd() {
        val run = ringing(checkin("c", math(count = 1)))
        run.solve()
        assertNull(run.step)
        assertFalse(run.complete())
        assertEquals(SlotResult.DONE, store.result(day, "c", "12:00")!!.status)
        run.close()
        assertTrue(store.pending.isEmpty())
    }

    @Test
    fun aTestRingLogsNothing() {
        val run = ringing(checkin("c", questions(yes)), practice = true)
        run.answers["q1"] = true
        assertEquals(1, run.submit(listOf(yes)))
        assertFalse(run.complete())
        assertNull(store.result(day, "c", "12:00"))
        val plain = ringing(checkin("d"), practice = true)
        plain.nextStep()
        plain.complete()
        assertNull(store.result(day, "d", "12:00"))
    }

    @Test
    fun aTaskDoneSaysSoForAFollowUp() {
        val run = ringing(checkin("t", task = true))
        run.nextStep()
        assertTrue(run.complete())
        assertTrue(run.taskDone)
        assertTrue(run.latest.taskDone)
        assertFalse(run.latest.enabled)
        // A test ring of a task doesn't finish it.
        val test = ringing(checkin("u", task = true), practice = true)
        test.nextStep()
        assertFalse(test.complete())
    }

    @Test
    fun earlyIsOnlyForATimeNotRingingAlready() {
        store.checkins = listOf(checkin("c"))
        val ahead = CheckingIn.of(store, Pending("c", day, "12:00"), early = true, clock = clock)!!
        assertTrue(ahead.early)
        assertFalse(ahead.editing)
        assertEquals(listOf(Step.Dismiss), ahead.steps)
        ahead.nextStep()
        ahead.complete()
        assertTrue(store.result(day, "c", "12:00")!!.early)
        store.addPending(Pending("c", day, "18:00"))
        assertFalse("ringing: not early", CheckingIn.of(store, Pending("c", day, "18:00"), early = true, clock = clock)!!.early)
        assertNull("deleted", CheckingIn.of(store, Pending("gone", day)))
    }

    @Test
    fun fixingAPastDayAsksTheQuestionsWithWhatWasAnswered() {
        store.checkins = listOf(checkin("c", math(), questions(yes, weight)))
        store.saveAnswers(day, "c", "12:00", mapOf("q1" to false), values = mapOf("w" to "80"))
        val run = CheckingIn.of(store, Pending("c", day, "12:00"), clock = clock)!!
        assertEquals(listOf(Step.Survey(listOf(yes, weight))), run.steps)
        run.prefill()
        assertEquals(mapOf("q1" to false), run.answers)
        assertEquals(mapOf("w" to "80"), run.values)
        run.answers["q1"] = true
        run.submit(listOf(yes, weight))
        assertFalse(run.complete())
        assertEquals(mapOf("q1" to true), store.result(day, "c", "12:00")!!.answers)
    }

    @Test
    fun withoutATimeItsTheNearestOne() {
        store.checkins = listOf(checkin("c").copy(times = listOf(AlarmTime(7, 0), AlarmTime(21, 0))))
        val run = CheckingIn.of(store, Pending("c", day), clock = clock)!!
        assertTrue(run.slot, run.slot == "07:00" || run.slot == "21:00")
        assertEquals("09:30", CheckingIn.of(store, Pending("c", day, "09:30"), clock = clock)!!.slot)
    }

    @Test
    fun pickingTodaysTasksTurnsThemOn() {
        val backlog = (1..4).map { Library.task("b$it").copy(name = "Task $it", enabled = false) }
        store.checkins = backlog + Library.task("a").copy(enabled = true)
        val run = ringing(checkin("c", pick(3)))
        assertEquals("3 wanted, 1 active", 2, run.toPick(3))
        assertEquals("no more than the backlog has", 4, run.toPick(9))
        run.picked += "b3"
        run.picked += "b1"
        val on = run.addPicked()
        assertEquals(listOf("b3", "b1"), on.map { it.id })
        assertTrue(on.all { it.enabled })
        assertTrue(store.checkin("b3")!!.enabled)
        assertFalse(store.checkin("b2")!!.enabled)
        assertTrue(run.picked.isEmpty())
        assertNull(run.step)
        // A test ring changes nothing.
        val test = ringing(checkin("d", pick(5)), practice = true)
        test.picked += "b2"
        assertTrue(test.addPicked().isEmpty())
        assertFalse(store.checkin("b2")!!.enabled)
    }
}

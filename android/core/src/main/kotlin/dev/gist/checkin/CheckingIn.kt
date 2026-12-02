package dev.gist.checkin

import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/**
 * One check-in being done on the alarm screen: ringing ([forced]), done ahead of its time
 * ([early]), or a past day being fixed (neither). Its steps in order, where you are in them,
 * the answers so far, and what each step does to the [store] when it's finished. The screen
 * (Android's CheckinActivity) shows the current step and calls these as you go.
 */
class CheckingIn private constructor(
    private val store: Store,
    /** The time being answered. */
    val target: Pending,
    val checkin: Checkin,
    /** Waiting in the alarm list: it rang, and the screen is the alarm. */
    val forced: Boolean,
    /** Done now, ahead of its ring (which then stays quiet). */
    val early: Boolean,
    private val clock: Clock,
    private val rnd: Random,
) {
    /** A step as the screen shows it (a check-in's steps, or a single Dismiss when it has none). */
    sealed class Step {
        data class Math(val count: Int, val level: Int) : Step()
        data class Scan(val code: String, val label: String) : Step()
        data class Survey(val questions: List<Question>) : Step()
        data class PickTasks(val count: Int) : Step()
        object Dismiss : Step()
    }

    /** Fixing a past day's answers in History: the questions only, nothing rings. */
    val editing: Boolean get() = !forced && !early

    val steps: MutableList<Step> = buildSteps()
    var stepIndex = 0
        private set

    /** The step on screen, or null once they're all done. */
    val step: Step? get() = steps.getOrNull(stepIndex)

    /** Math problems solved in this step. */
    var solved = 0
        private set
    private var current: MathGen.Problem? = null

    /** Scan steps swapped for math ("Can't scan?"). */
    val fallbacks = mutableSetOf<Int>()

    /** Yes/no answers so far, by question. */
    val answers = mutableMapOf<String, Boolean>()

    /** Typed answers (number and text questions), as typed. */
    val values = mutableMapOf<String, String>()

    /** Backlog tasks ticked on a pick-tasks step, in the order ticked. */
    val picked = linkedSetOf<String>()

    /** When the steps first showed (Start check-in), epoch ms; for how long it took. */
    var startedAt: Long? = null

    /** The time ("HH:mm") the answers are saved under; the nearest of its times if unknown. */
    val slot: String = target.time.ifEmpty {
        AlarmPlan.nearestTime(checkin, Instant.ofEpochMilli(clock.now()).atZone(ZoneId.systemDefault()).toLocalTime()).toString()
    }

    private fun buildSteps(): MutableList<Step> {
        if (editing) return mutableListOf(Step.Survey(checkin.questions))
        // A pick-tasks step with enough tasks already active is satisfied: left out.
        val list: MutableList<Step> = Steps.active(checkin).mapNotNull { st ->
            when (st.kind) {
                Steps.MATH -> Step.Math(st.mathCount, st.mathLevel)
                Steps.SCAN -> Step.Scan(st.scanCode!!, st.scanLabel)
                Steps.PICK_TASKS -> Step.PickTasks(st.pickCount).takeIf { store.activeTasks.size < st.pickCount }
                else -> Step.Survey(st.questions)
            }
        }.toMutableList()
        if (list.isEmpty()) list += Step.Dismiss
        return list
    }

    /** Fixing a past day: start from what was answered then. */
    fun prefill() {
        if (!editing) return
        store.result(target.day, checkin.id, slot)?.let {
            answers.putAll(it.answers)
            values.putAll(it.values)
        }
    }

    /** Back where you were (the screen was rebuilt): step [index], [solvedHere] problems in, [fellBack] scans swapped. */
    fun restore(index: Int, solvedHere: Int, fellBack: Collection<Int>) {
        fellBack.forEach { useScanFallback(it) }
        stepIndex = index.coerceIn(0, steps.size - 1)
        solved = solvedHere
    }

    /** The steps are showing (Start check-in, or nothing rang): how long it took counts from now. */
    fun begin() {
        if (startedAt == null) startedAt = clock.now()
    }

    /**
     * How long this check-in took: from its first ring to Start check-in, and from then to now.
     * Only for real check-ins that count (not tests, soft ones, or fixing a day in History).
     */
    fun took(): Took? {
        if (target.practice || !checkin.counted || editing) return null
        val now = clock.now()
        val begun = startedAt ?: now
        val rang = if (early) null else store.result(target.day, checkin.id, slot)?.rangAt
        return Took(rang?.let { ((begun - it) / 1000).coerceAtLeast(0).toInt() }, ((now - begun) / 1000).coerceAtLeast(0).toInt())
    }

    /** "Can't scan?": scan step [i] becomes very hard math. */
    fun useScanFallback(i: Int = stepIndex) {
        if (i in steps.indices && steps[i] is Step.Scan) steps[i] = Step.Math(FALLBACK_PROBLEMS, 4)
        fallbacks += i
    }

    /** On to the next step. True when that was the last. */
    fun nextStep(): Boolean {
        stepIndex++
        solved = 0
        current = null
        return stepIndex >= steps.size
    }

    // ------------------------------------------------------------ math

    /** What an answer to a math problem did. */
    enum class MathResult { EMPTY, WRONG, NEXT_PROBLEM, STEP_DONE }

    /** The math problem on screen (a new one after a right or wrong answer). */
    fun problem(): MathGen.Problem {
        val step = step as? Step.Math ?: error("not a math step")
        return current ?: MathGen.make(step.level, rnd).also { current = it }
    }

    /** [entered] for the problem on screen. A wrong one gets a new problem; the step's last right one moves on. */
    fun answer(entered: String): MathResult {
        val text = entered.trim()
        if (text.isEmpty()) return MathResult.EMPTY
        val step = step as? Step.Math ?: return MathResult.EMPTY
        val p = problem()
        current = null
        if (text.toLongOrNull() != p.answer) return MathResult.WRONG
        solved++
        if (solved < step.count) return MathResult.NEXT_PROBLEM
        nextStep()
        return MathResult.STEP_DONE
    }

    // ------------------------------------------------------------ scanning

    /** A scanned [code]: right for the scan step on screen (then on to the next step)? */
    fun scanned(code: String): Boolean {
        val step = step as? Step.Scan ?: return false
        if (code != step.code) return false
        nextStep()
        return true
    }

    // ------------------------------------------------------------ questions

    /** Where answering [questions] stands: yes/no ones still unanswered, and a number that isn't one. */
    data class SurveyState(val left: Int, val badNumber: Boolean) {
        val canSubmit: Boolean get() = left == 0 && !badNumber
    }

    fun survey(questions: List<Question>): SurveyState = SurveyState(
        left = questions.count { !it.takesValue && !answers.containsKey(it.id) },
        badNumber = questions.any { it.type == Question.NUMBER && !values[it.id].isNullOrBlank() &&
            Question.cleanNumber(values.getValue(it.id)) == null },
    )

    /**
     * Submits [questions]' answers (logged, unless it's a test) and moves on: how many are on
     * track. Yes/no ones must all be answered; typed ones go in cleaned, empty ones as "" (which
     * clears a value saved before) and count as off track.
     */
    fun submit(questions: List<Question>): Int {
        val clean = questions.filter { !it.takesValue }.associate { it.id to answers.getValue(it.id) }
        val typed = questions.filter { it.takesValue }.associate { q ->
            val v = values[q.id].orEmpty().trim()
            q.id to (if (q.type == Question.NUMBER) Question.cleanNumber(v) ?: "" else v)
        }
        val good = questions.count { q -> if (q.takesValue) typed[q.id].orEmpty().isNotEmpty() else q.isGood(clean.getValue(q.id)) }
        if (!target.practice) store.saveAnswers(target.day, checkin.id, slot, clean, early, typed, took())
        nextStep()
        return good
    }

    // ------------------------------------------------------------ picking today's tasks

    /** How many backlog tasks a pick step for [count] still needs (no more than the backlog has). */
    fun toPick(count: Int): Int = minOf((count - store.activeTasks.size).coerceAtLeast(0), store.backlog.size)

    /** The ticked tasks go on today's list (not on a test): the ones turned on, to arm. Then on. */
    fun addPicked(): List<Checkin> {
        val on = if (target.practice) emptyList() else picked.mapNotNull { id ->
            store.updateCheckin(id) { it.copy(enabled = true) }
            store.checkin(id)
        }
        picked.clear()
        nextStep()
        return on
    }

    // ------------------------------------------------------------ finishing

    /**
     * The steps are done: a check-in without questions is logged as done (not on a test or when
     * fixing a day). True when it's a task that's now done (the screen offers a follow-up).
     */
    fun complete(): Boolean {
        if (checkin.questions.isEmpty() && !editing && !target.practice) {
            store.markDone(target.day, checkin.id, slot, early, took())
        }
        return taskDone
    }

    /** A real (not test) task that's done, here or by its answers. */
    val taskDone: Boolean get() = checkin.isTask && !target.practice && store.checkin(checkin.id)?.taskDone == true

    /** Its check-in as it is now (a done task has changed). */
    val latest: Checkin get() = store.checkin(checkin.id) ?: checkin

    /** No longer waiting: off the alarm list. */
    fun close() {
        store.removePending(target)
        store.prunePending()
    }

    companion object {
        /** How many very hard problems stand in for a scan you can't do. */
        const val FALLBACK_PROBLEMS = 5

        /**
         * [t] on screen: null if its check-in no longer exists. It's [early] only if asked and
         * it isn't waiting (ringing) already.
         */
        fun of(store: Store, t: Pending, early: Boolean = false, clock: Clock = Clock.SYSTEM, rnd: Random = Random.Default): CheckingIn? {
            val c = store.checkin(t.checkinId) ?: return null
            val forced = t in store.pending
            return CheckingIn(store, t, c, forced, early && !forced, clock, rnd)
        }
    }
}

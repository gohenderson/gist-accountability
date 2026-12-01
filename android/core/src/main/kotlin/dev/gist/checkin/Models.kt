package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A question a check-in asks. [type]:
 *  - [YES_NO]: answered Yes or No; [yesIsGood] says which counts as "on track";
 *  - [NUMBER] / [TEXT]: you type a value (a weight, a note). Always optional: answering is
 *    on track, leaving it empty is off track. (A yes/no question changed to one of these
 *    keeps its old yes/no answers, judged by [yesIsGood], so its history doesn't change.)
 */
data class Question(val id: String, val text: String, val yesIsGood: Boolean = false, val type: String = YES_NO) {
    fun isGood(answer: Boolean): Boolean = answer == yesIsGood

    /** Answered by typing a value rather than Yes / No. */
    val takesValue: Boolean get() = type != YES_NO

    /** Was [r] (one time's result) on track for this question? null: it says nothing about it. */
    fun onTrack(r: SlotResult): Boolean? = when {
        !takesValue -> r.answers[id]?.let { isGood(it) }
        r.values.containsKey(id) -> r.values.getValue(id).isNotBlank() // "": asked and left empty
        else -> r.answers[id]?.let { isGood(it) } // answered back when it was yes/no; else not asked yet
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("text", text).put("yesIsGood", yesIsGood)
        .apply { if (type != YES_NO) put("type", type) }

    companion object {
        const val YES_NO = "yesNo"
        const val NUMBER = "number"
        const val TEXT = "text"
        val TYPES = listOf(YES_NO, NUMBER, TEXT)

        fun fromJson(o: JSONObject, id: String = o.optString("id", "")): Question =
            Question(id, o.optString("text", ""), o.optBoolean("yesIsGood", false),
                o.optString("type", YES_NO).takeIf { it in TYPES } ?: YES_NO)

        /** A typed number as Gist keeps it: "182.4", "-3", "1,5" → "1.5"; null if it isn't one. */
        fun cleanNumber(input: String): String? {
            val t = input.trim().replace(',', '.')
            if (!Regex("""[+-]?(\d+\.?\d*|\.\d+)""").matches(t)) return null
            return java.math.BigDecimal(t).stripTrailingZeros().toPlainString()
        }
    }
}

/** A time of day an alarm rings. */
/**
 * A time of day a check-in rings: a timed trigger. [days]: the days it rings on (null: the
 * check-in's [Checkin.repeat]). [where] / [place]: optionally only when you're at
 * ([Trigger.AT]) or away from ([Trigger.AWAY]) a place at that moment.
 */
data class AlarmTime(
    val hour: Int,
    val minute: Int,
    val days: Repeat? = null,
    val where: String = Trigger.ANYWHERE,
    val place: Place? = null,
) : Comparable<AlarmTime> {
    /** Does ringing depend on where you are? */
    val usesLocation: Boolean get() = where != Trigger.ANYWHERE && place != null

    override fun compareTo(other: AlarmTime): Int = (hour * 60 + minute) - (other.hour * 60 + other.minute)

    /** Stored as "HH:mm", e.g. "07:00". */
    override fun toString(): String = String.format(java.util.Locale.ROOT, "%02d:%02d", hour, minute)

    companion object {
        fun parse(s: String): AlarmTime? {
            val parts = s.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
            return if (h in 0..23 && m in 0..59) AlarmTime(h, m) else null
        }
    }
}

/**
 * One alarm with its own times and steps. It rings at each of [times] on the days [repeat]
 * allows (or on its place / movement [trigger]). When it rings, its [steps] run in order:
 * any number of math, scan and question steps (see [StepConfig]). With none, it's just Dismiss.
 * [aboutYesterday]: answers are logged for the previous day (e.g. a morning check-in
 * asking about last night).
 */
data class Checkin(
    val id: String,
    val name: String,
    val times: List<AlarmTime> = listOf(AlarmTime(12, 0)),
    val repeat: Repeat = Repeat.EVERY_DAY,
    val enabled: Boolean = true,
    val aboutYesterday: Boolean = false,
    val steps: List<StepConfig> = emptyList(),
    val soundUri: String? = null,  // null = phone's default alarm sound, SILENT = vibrate only, QUIET = no alarm
    val soundTitle: String = "",   // shown in the app (and kept in backups)
    val background: Background = Background(), // shown while ringing; media in Backgrounds
    val events: List<Trigger> = emptyList(), // event triggers: arriving / leaving a place, running
    val category: String = "",               // for grouping on the start page; "" = none
    /**
     * How hard it holds you to it:
     *  - [STRICT] (default): the steps are the only way to stop it; counted in the stats.
     *  - [SOFT]: can be snoozed or dismissed without the steps, doesn't pull itself back to
     *    the front, and is left out of every stat (score, history, averages, CSV).
     *  - [VOICE]: no alarm at all: it speaks [voiceText] (or plays its recorded clip) through
     *    your headphones, e.g. encouragement 30 minutes into a run. Not in the stats either.
     */
    val commitment: String = STRICT,
    val snoozeMinutes: Int = DEFAULT_SNOOZE, // soft alarms only
    val voiceSource: String = VOICE_TEXT,    // voice only: VOICE_TEXT (spoken) or VOICE_CLIP (recorded)
    val voiceText: String = "",
    val voiceHeadphonesOnly: Boolean = true, // voice only: stay quiet when nothing's plugged in / paired
    /**
     * A one-time task ("Call John"): doing it once (finishing it, Do it now, or dismissing a
     * soft one) completes it: it turns off and moves to Done tasks. Its triggers are like any
     * check-in's (usually a time "On a specific date"); with none it's a backlog item that
     * waits on the start page until you do it. Left out of the overall score.
     */
    val task: Boolean = false,
    /** A task that's been done: when (epoch ms). Done tasks are off and listed apart. */
    val doneAt: Long? = null,
    /** When this task last went into the backlog (epoch ms); stamped by [Store.checkins]. */
    val backlogAt: Long? = null,
    /** Free text: what it's about, notes (several lines). */
    val description: String = "",
    /** Roughly how long it takes: one of [TIME_COMMITMENTS], or "" if not set. */
    val timeCommitment: String = "",
    /** A follow-up task: the id of the task it continues ("Sand the patch" → "Replace the liner"). */
    val followsUp: String? = null,
    /**
     * A note: a name and a description (with a category, and shared like the rest), on the
     * Notes tab. It never rings: no triggers, steps or alarm ([Library.note]).
     */
    val note: Boolean = false,
    /** The note a check-in or task points to ("See: Laundry rules"), by id, or null. */
    val seeNote: String? = null,
    /** Connections (Links) it's shared with, read-only: they see it, you change it. */
    val sharedWith: Set<String> = emptySet(),
    /**
     * A shared task of yours: who can do it. "" anyone it's shared with (and you); Assign.ME
     * only you; or a connection's id: only them.
     */
    val assignee: String = "",
    /** A task someone else finished for you: their name. */
    val doneBy: String? = null,
    /**
     * Added from a connection: "<link id>/<their id>". Its name and description stay theirs
     * (updated when they change them); everything else (alarms, times, steps) is yours.
     */
    val linkedFrom: String? = null,
    /** Who can do it, as they shared it: Assign.ANYONE, LINK_YOU, LINK_OWNER or LINK_OTHER. */
    val linkedAssignee: String = "",
    /** They removed it (or stopped sharing it): it stays in your list, marked. */
    val linkedGone: Boolean = false,
    /** When it was last seen done on their side (to notice when that changes). */
    val linkedDoneAt: Long? = null,
    /** When it was last changed (epoch ms), stamped by Store.checkins: the later edit wins between your devices. */
    val updatedAt: Long? = null,
) {
    /** Added from a connection. */
    val isLinked: Boolean get() = linkedFrom != null
    val linkId: String? get() = linkedFrom?.substringBefore('/')
    val sourceId: String? get() = linkedFrom?.substringAfter('/')

    /** Something shared with you that you may do (tasks: anyone's, or assigned to you; check-ins: always). */
    val youCanDo: Boolean get() = !isTask || linkedAssignee == Assign.ANYONE || linkedAssignee == Assign.YOU ||
        linkedAssignee.isEmpty()

    val isTask: Boolean get() = task
    val taskDone: Boolean get() = task && doneAt != null
    /** A task that's off (and not done) waits in the backlog; on, it's active. */
    val inBacklog: Boolean get() = task && !enabled && doneAt == null

    val soft: Boolean get() = commitment == SOFT
    /** Reminds with a silent notification instead of an alarm ([QUIET]). */
    val quiet: Boolean get() = soundUri == QUIET
    val voice: Boolean get() = commitment == VOICE

    /** Only strict check-ins count in the stats. */
    val counted: Boolean get() = commitment == STRICT

    /** The days [t] rings on: its own, or the check-in's repeat rule. */
    fun daysFor(t: AlarmTime): Repeat = t.days ?: repeat

    /** Does any time have days of its own? */
    val perTimeDays: Boolean get() = times.any { it.days != null }

    /** Event triggers that watch a place. */
    val placeEvents: List<Trigger> get() = events.filter { it.isPlace }

    /** Event triggers that watch for running. */
    val runEvents: List<Trigger> get() = events.filter { it.isMovement }

    /** Does anything about this check-in need the phone's location? */
    val usesLocation: Boolean get() = times.any { it.usesLocation } || events.any { it.usesLocation }

    /** A note (never rings), not a check-in or task. */
    val isNote: Boolean get() = note

    /** Has no triggers at all (it only rings when tested)? */
    val hasNoTriggers: Boolean get() = times.isEmpty() && events.isEmpty()

    /** Every question in its question steps, in order: these are what gets logged. */
    val questions: List<Question> get() = steps.filter { it.kind == Steps.QUESTIONS }.flatMap { it.questions }

    companion object {
        const val SILENT = "silent"
        /** No alarm at all: no sound, no vibration, no full screen; just a silent reminder notification. */
        const val QUIET = "quiet"

        const val STRICT = "strict"
        const val SOFT = "soft"
        const val VOICE = "voice"
        val COMMITMENTS = listOf(STRICT, SOFT, VOICE)
        const val VOICE_TEXT = "text"
        const val VOICE_CLIP = "clip"

        /** Snooze lengths a soft alarm can use, in minutes. */
        val SNOOZE_CHOICES = listOf(5, 10, 15, 20, 30)
        const val DEFAULT_SNOOZE = 10

        /** Time commitments, shortest first: key to name. */
        val TIME_COMMITMENTS = listOf(
            "minutes" to "A few minutes", "hour" to "An hour", "hours" to "A few hours",
            "day" to "A day", "days" to "A few days", "week" to "A week", "weeks" to "A few weeks",
            "month" to "A month", "months" to "A few months",
        )

        fun timeCommitmentName(key: String): String? = TIME_COMMITMENTS.firstOrNull { it.first == key }?.second
    }
}

/**
 * A check-in that has rung and is waiting for answers: which day the answers count for,
 * and which of the check-in's times ("HH:mm") rang. An empty [time] means its first time.
 * [practice]: a test ring from the edit page. It runs the steps like a real one but logs
 * nothing, so it never counts as (or closes) a real ring.
 */
data class Pending(val checkinId: String, val day: String, val time: String = "", val practice: Boolean = false)

/**
 * How long a check-in took, in seconds: [start] from the first ring to tapping Start check-in
 * ("getting started"; null when done early, before it rang), and [steps] from then to done
 * ("doing it").
 */
data class Took(val start: Int?, val steps: Int) {
    val total: Int get() = (start ?: 0) + steps

    companion object {
        /** "42s", "3m 05s", "1h 02m" */
        fun text(seconds: Int): String = when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "%dm %02ds".format(seconds / 60, seconds % 60)
            else -> "%dh %02dm".format(seconds / 3600, seconds / 60 % 60)
        }
    }
}

/** One time's answers: question id → answer (yes/no questions). */
typealias Answers = Map<String, Boolean>

/** One time's typed answers: question id → value (number and text questions); "" when left empty. */
typealias Values = Map<String, String>

/**
 * What happened with one check-in at one time on one day.
 * [status]: RANG (rang, not finished: counts as missed), ANSWERED (questions answered),
 * DONE (finished a check-in without questions), SKIPPED (skipped before it rang).
 * [early]: finished before the alarm time.
 */
data class SlotResult(
    val status: String,
    val answers: Answers = emptyMap(),
    val early: Boolean = false,
    val soft: Boolean = false, // logged by a soft or voice check-in: kept for scheduling, left out of stats
    val values: Values = emptyMap(),
    /** When it first rang (epoch ms), while it waits to be done; for [Took]. */
    val rangAt: Long? = null,
    /** How long it took, for check-ins that count (not soft ones, not tests). */
    val took: Took? = null,
) {
    /** Finished or skipped: the alarm for this time no longer needs to ring. */
    val closed: Boolean get() = status != RANG

    companion object {
        const val RANG = "rang"
        const val ANSWERED = "answered"
        const val DONE = "done"
        const val SKIPPED = "skipped"
        const val DISMISSED = "dismissed" // a soft alarm dismissed without its steps
    }
}

package dev.gist.checkin

import java.time.LocalDate
import java.time.LocalTime

/**
 * The edit pages' rules: what each change on a check-in's page (and a step's page) does to the
 * check-in. Each takes the check-in as it is and returns it changed; the page saves it and
 * re-arms its alarms (Android: CheckinEditActivity, StepEditActivity).
 */
object CheckinEdits {
    // ------------------------------------------------------------ on, off, task

    /** The alarm on or off. Turning a done task back on puts it back on the list. */
    fun setEnabled(c: Checkin, on: Boolean): Checkin = c.copy(enabled = on, doneAt = if (on) null else c.doneAt)

    /** A one-time task, or not: either way it isn't done. */
    fun setTask(c: Checkin, on: Boolean): Checkin = c.copy(task = on, doneAt = null)

    // ------------------------------------------------------------ times

    /** Where the time picker starts for a new time: an hour after the last one (7:00 for the first). */
    fun newTimeStart(c: Checkin): AlarmTime = AlarmTime(((c.times.lastOrNull()?.hour ?: 6) + 1) % 24, 0)

    /**
     * Time [index] set to [hour]:[minute], or a new time when [index] is null (or past the end).
     * A changed time keeps its own days; a new one rings on the check-in's days. Turns it on.
     */
    fun setTime(c: Checkin, index: Int?, hour: Int, minute: Int): Checkin {
        val list = c.times.toMutableList()
        if (index != null && index in list.indices) list[index] = list[index].copy(hour = hour, minute = minute)
        else list += AlarmTime(hour, minute)
        return c.copy(times = list.distinct().sorted(), enabled = true)
    }

    /** Time [i] changed by [f] (its days, where, place); the times stay in order, without repeats. */
    fun editTime(c: Checkin, i: Int, f: (AlarmTime) -> AlarmTime): Checkin =
        if (i !in c.times.indices) c
        else c.copy(times = c.times.toMutableList().apply { this[i] = f(this[i]) }.distinct().sorted())

    fun removeTime(c: Checkin, i: Int): Checkin = c.copy(times = c.times.filterIndexed { k, _ -> k != i })

    /** Today if [time] is still ahead at [now], else tomorrow. */
    fun nextDate(time: AlarmTime?, today: LocalDate = LocalDate.now(), now: LocalTime = LocalTime.now()): LocalDate =
        if (time == null || LocalTime.of(time.hour, time.minute).isAfter(now)) today else today.plusDays(1)

    /**
     * "+ Add trigger": a time an hour after the last one (7:00 for the first). A task's rings
     * once, on the next day it can; others repeat like the check-in. Turns it on.
     */
    fun addTrigger(c: Checkin, today: LocalDate = LocalDate.now(), now: LocalTime = LocalTime.now()): Checkin {
        val last = c.times.lastOrNull()
        val hour = ((last?.hour ?: 7) + if (last == null) 0 else 1) % 24
        val days = if (c.isTask) Repeat.once(nextDate(AlarmTime(hour, 0), today, now)) else c.repeat
        return c.copy(times = (c.times + AlarmTime(hour, 0, days = days)).distinct().sorted(), enabled = true)
    }

    // ------------------------------------------------------------ events (places and runs)

    fun editEvent(c: Checkin, j: Int, f: (Trigger) -> Trigger): Checkin =
        if (j !in c.events.indices) c else c.copy(events = c.events.toMutableList().apply { this[j] = f(this[j]) })

    fun removeEvent(c: Checkin, j: Int): Checkin = c.copy(events = c.events.filterIndexed { k, _ -> k != j })

    /** The kinds a trigger can be, in the order the page offers them. */
    val KINDS = listOf(Trigger.TIME, Trigger.ARRIVE, Trigger.LEAVE, Trigger.RUN_START, Trigger.RUN_END, Trigger.RUN_FOR)

    /** Trigger [n]'s kind (times first, then events). */
    fun kindOf(c: Checkin, n: Int): String = if (n < c.times.size) Trigger.TIME else c.events[n - c.times.size].kind

    /**
     * Trigger [n] (times first, then events) becomes [kind], keeping its days: a time becomes an
     * event (keeping its place for arrive / leave), an event a time (at the start of its window,
     * else 7:00), or an event another event ("partway into a run" gets a time in; a minimum run
     * length doesn't carry over). The check-in, and the event's index if it's an event now.
     */
    fun changeKind(c: Checkin, n: Int, kind: String): Pair<Checkin, Int?> {
        val isTime = n < c.times.size
        if (kind == kindOf(c, n)) return c to (if (isTime) null else n - c.times.size)
        val runFor = if (kind == Trigger.RUN_FOR) Trigger.DEFAULT_RUN_FOR else 0
        return when {
            isTime && kind != Trigger.TIME -> {
                val tm = c.times[n]
                val ev = Trigger(kind = kind, days = c.daysFor(tm), minRunMinutes = runFor,
                    place = if (kind == Trigger.ARRIVE || kind == Trigger.LEAVE) tm.place else null)
                c.copy(times = c.times.filterIndexed { k, _ -> k != n }, events = c.events + ev) to c.events.size
            }
            !isTime && kind == Trigger.TIME -> {
                val j = n - c.times.size
                val ev = c.events[j]
                val t = AlarmTime(ev.windowStart?.hour ?: 7, ev.windowStart?.minute ?: 0, days = ev.days)
                c.copy(times = (c.times + t).distinct().sorted(), events = c.events.filterIndexed { k, _ -> k != j }) to null
            }
            else -> {
                val j = n - c.times.size
                editEvent(c, j) { it.copy(kind = kind, minRunMinutes = runFor) } to j
            }
        }
    }

    // ------------------------------------------------------------ sharing

    /**
     * Shared with [chosen] among the connections [listed] on the page; ones not listed (not
     * connected now) stay as they are. Unshared from the one who could do it, anyone can.
     */
    fun shareWith(c: Checkin, listed: Set<String>, chosen: Set<String>): Checkin {
        val shared = (c.sharedWith - listed) + (chosen intersect listed)
        return c.copy(sharedWith = shared, assignee = if (c.assignee in listed && c.assignee !in shared) "" else c.assignee)
    }

    // ------------------------------------------------------------ notes

    /** A new note for [c], in its category, to point it at. */
    fun newNote(c: Checkin, id: String = Ids.newId()): Checkin =
        Library.note(id).copy(name = "Note for ${c.name}", category = c.category)

    // ------------------------------------------------------------ questions (a step's page)

    /** Question [q] saved with [text], [yesIsGood] and [type]; a new one when [q] is null. Empty text: unchanged. */
    fun saveQuestion(s: StepConfig, q: Question?, text: String, yesIsGood: Boolean, type: String,
                     newId: () -> String = Ids::newId): StepConfig {
        val t = text.trim()
        if (t.isEmpty()) return s
        val list = s.questions.toMutableList()
        if (q == null) {
            list += Question(newId(), t, yesIsGood, type)
        } else {
            val i = list.indexOfFirst { it.id == q.id }
            if (i >= 0) list[i] = q.copy(text = t, yesIsGood = yesIsGood, type = type)
        }
        return s.copy(questions = list)
    }

    fun removeQuestion(s: StepConfig, id: String): StepConfig = s.copy(questions = s.questions.filter { it.id != id })

    /** Question [index] one up. */
    fun moveQuestionUp(s: StepConfig, index: Int): StepConfig {
        val list = s.questions.toMutableList()
        if (index > 0 && index < list.size) list.add(index - 1, list.removeAt(index))
        return s.copy(questions = list)
    }

    // ------------------------------------------------------------ deleting

    /** Check-in [id] gone from the list, and from what's waiting. (Its alarms and media are the phone's.) */
    fun delete(store: Store, id: String) {
        store.checkins = store.checkins.filter { it.id != id }
        store.prunePending()
    }
}

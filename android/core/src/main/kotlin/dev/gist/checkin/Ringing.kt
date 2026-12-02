package dev.gist.checkin

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What an alarm does when its time comes, and Snooze and Dismiss for soft ones: what's logged,
 * what waits, and whether it sounds, is silent, is spoken, or first needs to know where the
 * phone is. The phone does the rest (the sound, notifications, arming the next ring); Android's
 * AlarmReceiver and SoftAlarm call this.
 */
class Ringing(private val store: Store, private val clock: Clock = Clock.SYSTEM) {
    companion object {
        /** A "N minutes into a run" milestone of [c] (its run trigger [index]): rings once per run. */
        fun milestoneKey(c: Checkin, index: Int, t: Trigger) = "${c.id}:$index:${t.minRunMinutes}"
    }

    /** What a fired alarm comes to. */
    sealed class Fired {
        /** Its check-in was deleted since it was armed: nothing. */
        object Gone : Fired()

        /** Done early or skipped already: stays quiet (arm the next ring). */
        object Closed : Fired()

        /** Only when at / away from a place: find out where the phone is, then [placeChecked]. */
        data class Locate(val due: List<AlarmTime>) : Fired()

        /** Rings (see [Rang]). */
        data class Rings(val rang: Rang) : Fired()
    }

    /** How a ring goes, once it's decided it rings. */
    sealed class Rang {
        abstract val checkin: Checkin

        /** A voice check-in: said aloud, logged as done (so "once a day" holds). */
        data class Speak(override val checkin: Checkin) : Rang()

        /** No alarm sound (or this device doesn't ring): a silent notification; it waits on the start page. */
        data class Silent(override val checkin: Checkin, val pending: Pending) : Rang()

        /** The alarm sounds and its screen shows. */
        data class Sound(override val checkin: Checkin, val pending: Pending) : Rang()
    }

    /** The time an alarm is for: as armed ("HH:mm"), else the check-in's nearest. */
    fun timeOf(c: Checkin, armed: String?): String =
        armed?.takeIf { AlarmTime.parse(it) != null } ?: AlarmPlan.nearestTime(c, now().toLocalTime()).toString()

    /** The day an alarm is for: as armed, else today's (yesterday's before 4 AM, or for "about yesterday" ones). */
    fun dayOf(c: Checkin, armed: String?): String = armed ?: Days.forAlarmNow(c.aboutYesterday, now())

    /**
     * Check-in [id]'s alarm for [time] on [day] went off. [test]: a test ring (logs nothing).
     * [fromPlace]: set off by a place, or a snooze of a ring that already passed its place
     * check. [placeEvent]: set off by arriving or leaving (a voice may speak again).
     */
    fun fired(id: String, day: String, time: String, test: Boolean = false, fromPlace: Boolean = false,
              placeEvent: Boolean = false, date: LocalDate = now().toLocalDate()): Fired {
        val c = store.checkin(id) ?: return Fired.Gone
        // A voice set off by a place or a run can speak again within the same minute: those
        // triggers have their own once-a-day / once-per-run rules.
        val voiceEvent = c.voice && placeEvent
        if (!test && !voiceEvent && store.isClosed(day, c.id, time)) return Fired.Closed
        // Timed triggers at this time, on this day, that care where you are.
        val due = c.times.filter { it.toString() == time && c.daysFor(it).matches(date) }
        if (!test && !fromPlace && due.isNotEmpty() && due.all { it.usesLocation }) return Fired.Locate(due)
        return Fired.Rings(ring(c, day, time, test))
    }

    /**
     * Where the phone is, for [Fired.Locate]: [distanceTo] a place in metres (null: not known).
     * Rings if any of [due] allows it; otherwise it's logged as skipped ("–" in History) and null.
     */
    fun placeChecked(id: String, day: String, time: String, due: List<AlarmTime>, distanceTo: (Place) -> Double?): Rang? {
        val c = store.checkin(id) ?: return null
        if (due.any { Trigger.locationAllows(it.where, it.place, it.place?.let(distanceTo)) }) return ring(c, day, time, test = false)
        store.markSkipped(day, c.id, time)
        return null
    }

    private fun ring(c: Checkin, day: String, time: String, test: Boolean): Rang {
        if (c.voice) {
            if (!test) store.markDone(day, c.id, time)
            return Rang.Speak(c)
        }
        // A test ring logs nothing: no "missed" mark, and its answers aren't saved.
        if (!test) store.markRang(day, c.id, time, clock.now())
        val p = Pending(c.id, day, time, practice = test)
        store.addPending(p)
        return if ((c.quiet || !store.ringHere) && !test) Rang.Silent(c, p) else Rang.Sound(c, p)
    }

    /** Something waiting must be answered: not a test, not a soft one (those have Snooze / Dismiss). */
    val mustAnswer: Boolean get() = store.alarmPending.any { !it.practice && !store.isSoft(it) }

    /**
     * Stops soft alarm [p] without its steps: logged as dismissed (a soft result, so no stats).
     * [evenStrict]: a strict one too (this device doesn't ring: dismissed from its card).
     * Its check-in as it is now (a soft task is done by dismissing it), or null if nothing changed.
     */
    fun dismiss(p: Pending, evenStrict: Boolean = false): Checkin? {
        if (!store.isSoft(p) && !evenStrict) return null
        val c = store.checkin(p.checkinId) ?: return null
        if (!p.practice) store.markDismissed(p.day, c.id, timeOf(c, p.time.ifEmpty { null }))
        store.removePending(p)
        store.prunePending()
        return store.checkin(c.id) ?: c
    }

    /** Soft alarm [p] off for now: its check-in (it rings again after its snooze length), or null if it isn't soft. */
    fun snooze(p: Pending): Checkin? {
        if (!store.isSoft(p)) return null
        val c = store.checkin(p.checkinId) ?: return null
        store.removePending(p)
        store.prunePending()
        return c
    }

    /** [done] were answered (or dismissed or skipped) on another device: no longer waiting here. */
    fun closedElsewhere(done: List<Pending>) {
        if (done.isEmpty()) return
        done.forEach { store.removePending(it) }
        store.prunePending()
    }

    // ------------------------------------------------------------ places and runs

    /** Has [c] rung, or been done, on [day] (skips don't count), or is it waiting now? For "at most once a day". */
    fun rangToday(c: Checkin, day: String): Boolean =
        store.results(day, c.id).values.any { it.status != SlotResult.SKIPPED } ||
            store.pending.any { it.checkinId == c.id && !it.practice }

    /** The day and time ("HH:mm") a ring set off by a place or a run at [now] is for. */
    fun eventSlot(c: Checkin, now: LocalDateTime = now()): Pair<String, String> =
        Days.forAlarmNow(c.aboutYesterday, now) to String.format(java.util.Locale.ROOT, "%02d:%02d", now.hour, now.minute)

    /**
     * You went into ([entering]) or out of the place of check-in [id]'s place trigger [index]:
     * the check-in, if that rings it now (its days, its window, once a day).
     */
    fun placeCrossed(id: String, index: Int, entering: Boolean, now: LocalDateTime = now()): Checkin? {
        val c = store.checkin(id) ?: return null
        val t = c.placeEvents.getOrNull(index) ?: return null
        val rang = rangToday(c, Days.forAlarmNow(c.aboutYesterday, now))
        return c.takeIf { Trigger.placeEventRings(c, t, entering, now, rang) }
    }

    /** A run started ([finishedMinutes] null) or finished: the check-ins it rings. */
    fun runEvent(finishedMinutes: Int?, now: LocalDateTime = now()): List<Checkin> =
        store.checkins.filter { c ->
            c.runEvents.isNotEmpty() && run {
                val rang = rangToday(c, Days.forAlarmNow(c.aboutYesterday, now))
                c.runEvents.any { Trigger.runEventRings(c, it, finishedMinutes, now, rang) }
            }
        }

    /**
     * The run has lasted [minutes]: the check-ins a "N minutes into a run" trigger rings now,
     * each milestone once per run: its key ([keyPrefix] + [milestoneKey]) goes into [fired],
     * which the caller clears when a run starts.
     */
    fun runProgress(minutes: Int, fired: MutableSet<String>, keyPrefix: String = "", now: LocalDateTime = now()): List<Checkin> {
        val out = mutableListOf<Checkin>()
        for (c in store.checkins) {
            c.runEvents.forEachIndexed { i, t ->
                if (t.kind != Trigger.RUN_FOR || minutes < t.minRunMinutes.coerceAtLeast(1)) return@forEachIndexed
                if (!fired.add(keyPrefix + milestoneKey(c, i, t))) return@forEachIndexed // once per run
                val rang = rangToday(c, Days.forAlarmNow(c.aboutYesterday, now))
                if (Trigger.runProgressRings(c, t, minutes, now, rang)) out += c
            }
        }
        return out
    }

    private fun now(): LocalDateTime = Instant.ofEpochMilli(clock.now()).atZone(ZoneId.systemDefault()).toLocalDateTime()
}

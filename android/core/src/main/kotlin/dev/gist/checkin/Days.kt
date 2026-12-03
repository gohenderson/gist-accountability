package dev.gist.checkin

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

object Days {
    /** An alarm that rings before 4 AM is about the previous day. */
    private const val ROLLOVER_HOUR = 4

    fun today(): String = LocalDate.now().toString()

    /** The day a check-in ringing right now is about. */
    fun forAlarmNow(aboutYesterday: Boolean, now: LocalDateTime = LocalDateTime.now()): String {
        val date = now.toLocalDate().toString()
        return GoCore.pick(GoCore.DAYS, { "forAlarm $date ${now.hour} $aboutYesterday" },
            { forAlarm(date, now.hour, aboutYesterday) }) { it.dayForAlarm(date, now.hour, aboutYesterday) }
    }

    /** Most recent first. */
    fun lastN(n: Int, today: LocalDate = LocalDate.now()): List<String> =
        GoCore.pick(GoCore.DAYS, { "last $n $today" }, { last(n, today.toString()) }) { it.lastDays(n, today.toString()) }

    /** The Kotlin core's [forAlarmNow], by local [date] ("2026-12-02") and [hour] (shared/core/vectors/days.json). */
    fun forAlarm(date: String, hour: Int, aboutYesterday: Boolean): String {
        val d = LocalDate.parse(date)
        var day = if (hour < ROLLOVER_HOUR) d.minusDays(1) else d
        if (aboutYesterday) day = day.minusDays(1)
        return day.toString()
    }

    /** The Kotlin core's [lastN]. */
    fun last(n: Int, today: String): List<String> {
        val d = LocalDate.parse(today)
        return (0 until n).map { d.minusDays(it.toLong()).toString() }
    }

    fun pretty(day: String): String =
        LocalDate.parse(day).format(DateTimeFormatter.ofPattern("EEEE, MMM d"))

    fun short(day: String): String =
        LocalDate.parse(day).format(DateTimeFormatter.ofPattern("EEE MMM d"))

    /** "21:30" → "9:30 PM" (in the phone's format); unparseable text is returned as is. */
    fun timeOf(hhmm: String): String = AlarmTime.parse(hhmm)?.let { time(it.hour, it.minute) } ?: hhmm

    fun time(hour: Int, minute: Int): String =
        LocalTime.of(hour, minute).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
}

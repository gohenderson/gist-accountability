import Foundation

/// One-off times a while from now: "Ring in…" on a check-in's page, and "Ring again in…"
/// after a ring that was one. Each is a time "On a specific date" (it rings once), so nothing
/// new is stored or synced. Adding one also clears this check-in's one-off times that have
/// already passed, so a series (basting the turkey every half hour) doesn't pile up. As on
/// Android (QuickTime.kt).
public enum QuickTime {
    /// The choices offered, in minutes.
    public static let choices = [5, 10, 15, 30, 45, 60, 90, 120]
    public static let defaultMinutes = 30
    /// The longest "Other…" allows: a day.
    public static let maxMinutes = 24 * 60

    public static func text(_ minutes: Int) -> String {
        if minutes < 60 { return "\(minutes) min" }
        if minutes % 60 == 0 { return minutes == 60 ? "1 hour" : "\(minutes / 60) hours" }
        return "\(minutes / 60) h \(minutes % 60) min"
    }

    /// The one-off time [minutes] from [now], to the nearest minute.
    public static func at(_ minutes: Int, now: Date = Date(), calendar: Calendar = .current) -> AlarmTime {
        let t = now.addingTimeInterval(TimeInterval(minutes * 60 + 30))
        let c = calendar.dateComponents([.hour, .minute], from: t)
        return AlarmTime(c.hour ?? 0, c.minute ?? 0, days: .onDate(Days.string(t, calendar: calendar)))
    }

    /// When one-off time [t] rings, or nil if it isn't one.
    public static func moment(_ t: AlarmTime, calendar: Calendar = .current) -> Date? {
        guard let days = t.days, days.kind == Repeat.once, let day = days.date,
              let start = Days.date(day, calendar: calendar) else { return nil }
        return calendar.date(bySettingHour: t.hour, minute: t.minute, second: 0, of: start)
    }

    /// [c] with a one-off time [minutes] from [now] (and without its one-off times that have
    /// passed), and the time it rings at; nil if it already rings then.
    public static func added(_ c: Checkin, minutes: Int, now: Date = Date(),
                             calendar: Calendar = .current) -> (checkin: Checkin, time: AlarmTime?) {
        let t = at(minutes, now: now, calendar: calendar)
        let ringsAt = moment(t, calendar: calendar) ?? now
        var out = c
        out.times = c.times.filter { tm in moment(tm, calendar: calendar).map { $0 > now } ?? true }
        if out.times.contains(where: { $0.hour == t.hour && $0.minute == t.minute && c.daysFor($0).matches(ringsAt, calendar: calendar) }) {
            return (out, nil)
        }
        out.times.append(t)
        out.times.sort()
        out.enabled = true
        return (out, t)
    }

    /// Was the ring at [slot] ("HH:mm") one of [c]'s one-off times, within the last day?
    public static func wasOneOff(_ c: Checkin, slot: String, now: Date = Date(), calendar: Calendar = .current) -> Bool {
        c.times.contains { tm in
            guard tm.description == slot, let m = moment(tm, calendar: calendar) else { return false }
            return m <= now.addingTimeInterval(60) && m > now.addingTimeInterval(-86_400)
        }
    }

    /// A time for "On a specific date" today when its time has passed: a few minutes from now,
    /// on a 5-minute mark (5 to 9 minutes ahead), as on Android.
    public static func laterToday(now: Date = Date(), calendar: Calendar = .current) -> AlarmTime {
        let minute = calendar.component(.minute, from: now)
        let ahead = 5 + (5 - minute % 5) % 5
        let t = now.addingTimeInterval(TimeInterval(ahead * 60))
        let c = calendar.dateComponents([.hour, .minute], from: t)
        return AlarmTime(c.hour ?? 0, c.minute ?? 0)
    }
}

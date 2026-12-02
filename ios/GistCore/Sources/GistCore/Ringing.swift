import Foundation

/// What an alarm does when it goes off on the iPhone, beyond what AlarmKit plays: rings set off
/// by a place or a run (said aloud, a quiet reminder, or the alarm), voice check-ins coming due,
/// what's logged and what waits, and which waiting rings open full screen by themselves. The
/// same rules as the Android app's Ringing (android/core); AlarmKit and the app do the rest.
public enum Ringing {
    /// How a ring set off now goes.
    public enum Rang: Equatable {
        /// A voice check-in: said aloud, logged as done (so "once a day" holds).
        case speak(Checkin)
        /// No alarm sound: a quiet reminder; it waits on the start page.
        case silent(Checkin, Pending)
        /// The alarm sounds (through AlarmKit, a moment from now).
        case sound(Checkin, Pending)

        public var checkin: Checkin {
            switch self {
            case let .speak(c), let .silent(c, _), let .sound(c, _): return c
            }
        }
    }

    /// The time ("HH:mm") a ring set off at [now] is logged under.
    public static func timeNow(_ now: Date, calendar: Calendar = .current) -> String {
        AlarmTime(calendar.component(.hour, from: now), calendar.component(.minute, from: now)).description
    }

    /// [c] rings now, on [day] at [time], for a place or a run: logged (and waiting) unless that
    /// time is closed already (nil). A voice check-in can speak again within the same minute:
    /// places and runs have their own once-a-day / once-per-run rules.
    public static func ring(_ c: Checkin, day: String, time: String, data: inout GistData, waiting: inout [Pending],
                            at: Int = GistData.nowMs) -> Rang? {
        if c.isVoice {
            data.markDone(day: day, checkinId: c.id, time: time) // not counted; for "once a day"
            return .speak(c)
        }
        guard !data.isClosed(day: day, checkinId: c.id, time: time) else { return nil }
        data.markRang(day: day, checkinId: c.id, time: time, at: at)
        let p = Pending(checkinId: c.id, day: day, time: time)
        if !waiting.contains(p) { waiting.append(p) }
        return c.isQuiet ? .silent(c, p) : .sound(c, p)
    }

    /// The check-ins that ring because you went into or out of a place, and the day each is for.
    public static func forCrossing(_ crossing: PlaceCrossing, data: GistData, waiting: [Pending], now: Date,
                                   calendar: Calendar = .current) -> [(Checkin, String)] {
        data.checkins.compactMap { c -> (Checkin, String)? in
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let rang = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            return Places.eventRings(c, key: crossing.key, entering: crossing.inside, now: now, rangToday: rang,
                                     calendar: calendar) != nil ? (c, day) : nil
        }
    }

    /// The check-ins that ring because a run started ([finishedMinutes] nil) or finished.
    public static func forRun(finishedMinutes: Int?, data: GistData, waiting: [Pending], now: Date,
                              calendar: Calendar = .current) -> [(Checkin, String)] {
        data.checkins.compactMap { c -> (Checkin, String)? in
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let rang = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            return Runs.eventRings(c, finishedMinutes: finishedMinutes, now: now, rangToday: rang, calendar: calendar)
                ? (c, day) : nil
        }
    }

    /// The run has lasted [minutes]: the check-ins whose "N minutes into a run" is due (not in
    /// [fired] yet), with the day and the milestones that fire.
    public static func forRunProgress(minutes: Int, fired: Set<String>, data: GistData, waiting: [Pending], now: Date,
                                      calendar: Calendar = .current) -> [(Checkin, String, [String])] {
        data.checkins.compactMap { c -> (Checkin, String, [String])? in
            let day = Days.forAlarm(aboutYesterday: c.aboutYesterday, at: now, calendar: calendar)
            let rang = Places.rang(data, checkinId: c.id, day: day, waiting: waiting)
            let due = Runs.progressRings(c, minutes: minutes, fired: fired, now: now, rangToday: rang, calendar: calendar)
            return due.isEmpty ? nil : (c, day, due)
        }
    }

    /// Voice check-ins whose time just came: logged as done; the ones to say.
    public static func speakDue(data: inout GistData, now: Date, calendar: Calendar = .current) -> [Checkin] {
        Voice.due(data, now: now, calendar: calendar).compactMap { p -> Checkin? in
            data.markDone(day: p.day, checkinId: p.checkinId, time: p.time)
            return data.checkin(p.checkinId)
        }
    }

    /// Still waiting to be done: its check-in is there and on, and that time isn't closed (a
    /// test ring waits until it's ended).
    public static func stillWaiting(_ p: Pending, data: GistData) -> Bool {
        guard let c = data.checkin(p.checkinId) else { return false }
        if p.practice { return true }
        return c.enabled && !data.isClosed(day: p.day, checkinId: p.checkinId, time: p.time)
    }

    /// Opens full screen by itself: a test ring, or a strict one with an alarm when this device
    /// rings. Soft and No alarm ones wait on the start page.
    public static func opensFullScreen(_ p: Pending, data: GistData, ringHere: Bool) -> Bool {
        p.practice || (ringHere && (data.checkin(p.checkinId).map { $0.counted && !$0.isQuiet } ?? false))
    }

    /// [done] were answered (or dismissed or skipped) on another device: no longer waiting here.
    /// Whether a ring is one of them (a test ring never is).
    @discardableResult
    public static func closedElsewhere(_ done: [Pending], waiting: inout [Pending]) -> (Pending) -> Bool {
        let closed = Set(done.map { "\($0.checkinId)|\($0.day)|\($0.time)" })
        let isClosed: (Pending) -> Bool = { !$0.practice && closed.contains("\($0.checkinId)|\($0.day)|\($0.time)") }
        waiting.removeAll(where: isClosed)
        return isClosed
    }
}

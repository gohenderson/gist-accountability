import XCTest
@testable import GistCore

/// Rings set off by a place or a run, voice check-ins coming due, what waits and what opens
/// full screen. The Android app's RingingTest (android/core).
final class RingingTests: XCTestCase {
    /// Friday 15 January 2027, 12:00 UTC.
    private let noon = Date(timeIntervalSince1970: 1_800_014_400)
    private let day = "2027-01-15"
    private var utc: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }
    private let home = Place(name: "Home", lat: 52.0, lon: 4.0)

    private func checkin(_ id: String = "c", commitment: String = Checkin.strict, sound: String? = nil,
                         times: [AlarmTime] = [AlarmTime(7, 0)], events: [Trigger] = []) -> Checkin {
        Checkin(id: id, name: id, times: times, soundUri: sound, events: events, commitment: commitment)
    }

    func testTheTimeIsNowsHourAndMinute() {
        XCTAssertEqual(Ringing.timeNow(noon.addingTimeInterval(5 * 60 + 30), calendar: utc), "12:05")
    }

    func testARingIsLoggedAndWaitsOnce() {
        let c = checkin()
        var data = GistData(checkins: [c])
        var waiting: [Pending] = []
        let p = Pending(checkinId: "c", day: day, time: "12:00")
        XCTAssertEqual(Ringing.ring(c, day: day, time: "12:00", data: &data, waiting: &waiting, at: 5), .sound(c, p))
        XCTAssertEqual(waiting, [p])
        XCTAssertEqual(data.result(day: day, checkinId: "c", time: "12:00")?.status, SlotResult.rang)
        XCTAssertEqual(data.result(day: day, checkinId: "c", time: "12:00")?.rangAt, 5)
        // Again in the same minute: still waiting once.
        _ = Ringing.ring(c, day: day, time: "12:00", data: &data, waiting: &waiting)
        XCTAssertEqual(waiting, [p])
    }

    func testAClosedTimeStaysQuietAndNoAlarmIsSilent() {
        let c = checkin()
        var data = GistData(checkins: [c])
        var waiting: [Pending] = []
        data.markSkipped(day: day, checkinId: "c", time: "12:00")
        XCTAssertNil(Ringing.ring(c, day: day, time: "12:00", data: &data, waiting: &waiting))
        XCTAssertTrue(waiting.isEmpty)
        let quiet = checkin("q", sound: Checkin.quiet)
        data.checkins.append(quiet)
        guard case .silent? = Ringing.ring(quiet, day: day, time: "12:00", data: &data, waiting: &waiting) else { return XCTFail() }
        XCTAssertEqual(waiting.map(\.checkinId), ["q"])
    }

    func testAVoiceIsSpokenAndLoggedDoneEvenAgain() {
        let v = checkin("v", commitment: Checkin.voice)
        var data = GistData(checkins: [v])
        var waiting: [Pending] = []
        XCTAssertEqual(Ringing.ring(v, day: day, time: "12:00", data: &data, waiting: &waiting), .speak(v))
        XCTAssertEqual(data.result(day: day, checkinId: "v", time: "12:00")?.status, SlotResult.done)
        XCTAssertEqual(Ringing.ring(v, day: day, time: "12:00", data: &data, waiting: &waiting), .speak(v), "a place can say it again")
        XCTAssertTrue(waiting.isEmpty)
    }

    func testArrivingRingsAnArrivalOnceADay() {
        let arrive = checkin("a", events: [Trigger(kind: Trigger.arrive, place: home)])
        let leave = checkin("l", events: [Trigger(kind: Trigger.leave, place: home)])
        var data = GistData(checkins: [arrive, leave])
        let crossing = PlaceCrossing(key: home.key, inside: true, at: noon)
        let rings = Ringing.forCrossing(crossing, data: data, waiting: [], now: noon, calendar: utc)
        XCTAssertEqual(rings.map { $0.0.id }, ["a"])
        XCTAssertEqual(rings.first?.1, day)
        data.markRang(day: day, checkinId: "a", time: "12:00")
        XCTAssertTrue(Ringing.forCrossing(crossing, data: data, waiting: [], now: noon, calendar: utc).isEmpty, "once a day")
        XCTAssertEqual(Ringing.forCrossing(PlaceCrossing(key: home.key, inside: false, at: noon), data: data, waiting: [],
                                           now: noon, calendar: utc).map { $0.0.id }, ["l"])
    }

    func testRunsStartingFinishingAndPartwayIn() {
        let start = checkin("s", events: [Trigger(kind: Trigger.runStart)])
        let end = checkin("e", events: [Trigger(kind: Trigger.runEnd, minRunMinutes: 20)])
        let partway = checkin("p", events: [Trigger(kind: Trigger.runFor, minRunMinutes: 30)])
        let data = GistData(checkins: [start, end, partway])
        XCTAssertEqual(Ringing.forRun(finishedMinutes: nil, data: data, waiting: [], now: noon, calendar: utc).map { $0.0.id }, ["s"])
        XCTAssertTrue(Ringing.forRun(finishedMinutes: 10, data: data, waiting: [], now: noon, calendar: utc).isEmpty, "too short")
        XCTAssertEqual(Ringing.forRun(finishedMinutes: 25, data: data, waiting: [], now: noon, calendar: utc).map { $0.0.id }, ["e"])
        XCTAssertTrue(Ringing.forRunProgress(minutes: 29, fired: [], data: data, waiting: [], now: noon, calendar: utc).isEmpty)
        let due = Ringing.forRunProgress(minutes: 31, fired: [], data: data, waiting: [], now: noon, calendar: utc)
        XCTAssertEqual(due.map { $0.0.id }, ["p"])
        let key = due[0].2
        XCTAssertTrue(Ringing.forRunProgress(minutes: 40, fired: Set(key), data: data, waiting: [], now: noon, calendar: utc).isEmpty,
                      "once per run")
    }

    func testAVoiceThatJustCameDueIsSaidOnce() {
        let v = checkin("v", commitment: Checkin.voice, times: [AlarmTime(11, 59)])
        var data = GistData(checkins: [v])
        XCTAssertEqual(Ringing.speakDue(data: &data, now: noon, calendar: utc).map(\.id), ["v"])
        XCTAssertEqual(data.result(day: day, checkinId: "v", time: "11:59")?.status, SlotResult.done)
        XCTAssertTrue(Ringing.speakDue(data: &data, now: noon, calendar: utc).isEmpty)
    }

    func testWhatWaitsAndWhatOpensFullScreen() {
        let strict = checkin("c")
        let soft = checkin("s", commitment: Checkin.soft)
        let quiet = checkin("q", sound: Checkin.quiet)
        var data = GistData(checkins: [strict, soft, quiet])
        let p = Pending(checkinId: "c", day: day, time: "07:00")
        XCTAssertTrue(Ringing.stillWaiting(p, data: data))
        XCTAssertTrue(Ringing.opensFullScreen(p, data: data, ringHere: true))
        XCTAssertFalse(Ringing.opensFullScreen(p, data: data, ringHere: false), "this device doesn't ring")
        XCTAssertFalse(Ringing.opensFullScreen(Pending(checkinId: "s", day: day, time: "07:00"), data: data, ringHere: true))
        XCTAssertFalse(Ringing.opensFullScreen(Pending(checkinId: "q", day: day, time: "07:00"), data: data, ringHere: true))
        let test = Pending(checkinId: "q", day: day, time: "07:00", practice: true)
        XCTAssertTrue(Ringing.opensFullScreen(test, data: data, ringHere: false))
        data.markDone(day: day, checkinId: "c", time: "07:00")
        XCTAssertFalse(Ringing.stillWaiting(p, data: data))
        XCTAssertFalse(Ringing.stillWaiting(Pending(checkinId: "gone", day: day, time: "07:00"), data: data))
        data.update("s") { $0.enabled = false }
        XCTAssertFalse(Ringing.stillWaiting(Pending(checkinId: "s", day: day, time: "07:00"), data: data))
        XCTAssertTrue(Ringing.stillWaiting(Pending(checkinId: "s", day: day, time: "07:00", practice: true), data: data))
    }

    func testAnsweredElsewhereStopsWaitingButNotATest() {
        let a = Pending(checkinId: "a", day: day, time: "07:00")
        let b = Pending(checkinId: "b", day: day, time: "07:00")
        let test = Pending(checkinId: "a", day: day, time: "07:00", practice: true)
        var waiting = [a, b, test]
        let isClosed = Ringing.closedElsewhere([a], waiting: &waiting)
        XCTAssertEqual(waiting, [b, test])
        XCTAssertTrue(isClosed(a))
        XCTAssertFalse(isClosed(test))
    }
}

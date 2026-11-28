import XCTest
@testable import GistCore

/// "Ring in…" and "Ring again in…": one-off times a while from now, as on Android.
final class QuickTimeTests: XCTestCase {
    private var cal: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    private func date(_ s: String) -> Date {
        let f = ISO8601DateFormatter()
        return f.date(from: s)!
    }

    func testText() {
        XCTAssertEqual(QuickTime.text(5), "5 min")
        XCTAssertEqual(QuickTime.text(60), "1 hour")
        XCTAssertEqual(QuickTime.text(120), "2 hours")
        XCTAssertEqual(QuickTime.text(90), "1 h 30 min")
    }

    func testATimeFromNowRoundsToTheMinuteAndCanBeTomorrow() {
        let t = QuickTime.at(30, now: date("2026-11-28T10:14:40Z"), calendar: cal)
        XCTAssertEqual(t.description, "10:45")
        XCTAssertEqual(t.days, .onDate("2026-11-28"))
        let late = QuickTime.at(45, now: date("2026-11-28T23:40:00Z"), calendar: cal)
        XCTAssertEqual(late.description, "00:25")
        XCTAssertEqual(late.days, .onDate("2026-11-29"))
    }

    func testAddingClearsPassedOneOffTimesAndKeepsTheRest() {
        let now = date("2026-11-28T10:00:00Z")
        var c = Checkin(id: "baste", name: "Baste the turkey", times: [
            AlarmTime(7, 0),
            AlarmTime(9, 30, days: .onDate("2026-11-28")), // passed
            AlarmTime(11, 0, days: .onDate("2026-11-28")), // still ahead
        ])
        c.enabled = false
        let (out, t) = QuickTime.added(c, minutes: 30, now: now, calendar: cal)
        XCTAssertEqual(t?.description, "10:30")
        XCTAssertEqual(out.times.map(\.description), ["07:00", "10:30", "11:00"])
        XCTAssertTrue(out.enabled)
    }

    func testAddingWhenItAlreadyRingsThenChangesNothingNew() {
        let now = date("2026-11-28T06:30:00Z")
        let c = Checkin(id: "x", name: "X", times: [AlarmTime(7, 0)])
        let (out, t) = QuickTime.added(c, minutes: 30, now: now, calendar: cal)
        XCTAssertNil(t)
        XCTAssertEqual(out.times.map(\.description), ["07:00"])
    }

    func testWasOneOff() {
        let c = Checkin(id: "x", name: "X", times: [AlarmTime(7, 0), AlarmTime(10, 30, days: .onDate("2026-11-28"))])
        XCTAssertTrue(QuickTime.wasOneOff(c, slot: "10:30", now: date("2026-11-28T10:31:00Z"), calendar: cal))
        XCTAssertFalse(QuickTime.wasOneOff(c, slot: "07:00", now: date("2026-11-28T10:31:00Z"), calendar: cal))
        XCTAssertFalse(QuickTime.wasOneOff(c, slot: "10:30", now: date("2026-11-30T10:31:00Z"), calendar: cal))
        XCTAssertFalse(QuickTime.wasOneOff(c, slot: "10:30", now: date("2026-11-28T09:00:00Z"), calendar: cal))
    }

    func testLaterTodayIsOnAFiveMinuteMark() {
        XCTAssertEqual(QuickTime.laterToday(now: date("2026-11-28T10:12:00Z"), calendar: cal).description, "10:20")
        XCTAssertEqual(QuickTime.laterToday(now: date("2026-11-28T10:15:00Z"), calendar: cal).description, "10:20")
        XCTAssertEqual(QuickTime.laterToday(now: date("2026-11-28T10:16:00Z"), calendar: cal).description, "10:25")
    }
}

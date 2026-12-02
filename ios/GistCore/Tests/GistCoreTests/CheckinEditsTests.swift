import XCTest
@testable import GistCore

/// The check-in page's rules: on and off, tasks, times (and their days and where), places and
/// runs, sharing and questions. As the Android app's CheckinEditsTest (android/core) where the
/// pages work alike.
final class CheckinEditsTests: XCTestCase {
    private let home = Place(name: "Home", lat: 52.0, lon: 4.0)

    private func checkin(_ times: [AlarmTime] = []) -> Checkin {
        Checkin(id: "c", name: "Morning", times: times, repeat: Repeat(Repeat.weekly, [1, 2, 3, 4, 5]), enabled: false)
    }

    func testTurningATaskBackOnPutsItBackOnTheList() {
        var c = checkin()
        c.task = true
        c.doneAt = 5
        c.doneBy = "Jess"
        var off = c
        off.enabled = true
        CheckinEdits.setEnabled(&off, false)
        XCTAssertEqual(off.doneAt, 5, "off keeps when it was done")
        var on = c
        CheckinEdits.setEnabled(&on, true)
        XCTAssertNil(on.doneAt)
        var notTask = c
        CheckinEdits.setTask(&notTask, false)
        XCTAssertFalse(notTask.isTask)
        XCTAssertNil(notTask.doneAt)
        CheckinEdits.reopenTask(&c)
        XCTAssertTrue(c.enabled)
        XCTAssertNil(c.doneAt)
        XCTAssertNil(c.doneBy)
    }

    func testANewTimeIsAnHourAfterTheLastSkippingTakenOnes() {
        var c = checkin()
        CheckinEdits.addTime(&c)
        XCTAssertEqual(c.times, [AlarmTime(12, 0)])
        CheckinEdits.addTime(&c)
        XCTAssertEqual(c.times, [AlarmTime(12, 0), AlarmTime(13, 0)])
        var taken = checkin([AlarmTime(8, 30), AlarmTime(9, 30), AlarmTime(7, 30)])
        CheckinEdits.addTime(&taken)
        XCTAssertEqual(taken.times.map(\.description), ["07:30", "08:30", "09:30", "10:30"], "after 7:30, past the taken ones")
        var late = checkin([AlarmTime(23, 15)])
        CheckinEdits.addTime(&late)
        XCTAssertEqual(late.times.first, AlarmTime(0, 15), "wraps past midnight")
    }

    func testATimeKeepsItsDaysAndForgetsItsPlaceAnywhere() {
        var c = checkin([AlarmTime(7, 0, days: Repeat(Repeat.weekly, [6]))])
        CheckinEdits.setTime(&c, 0, hour: 6, minute: 45)
        XCTAssertEqual(c.times[0].description, "06:45")
        XCTAssertEqual(c.times[0].days, Repeat(Repeat.weekly, [6]))
        CheckinEdits.setTime(&c, 5, hour: 1, minute: 0) // no such time
        XCTAssertEqual(c.times.count, 1)
        CheckinEdits.setTime(&c, 0, AlarmTime(6, 45, where: Trigger.at, place: home))
        XCTAssertEqual(c.times[0].place, home)
        CheckinEdits.setTime(&c, 0, AlarmTime(6, 45, where: Trigger.anywhere, place: home))
        XCTAssertNil(c.times[0].place)
        // The check-in's own days clear the time's.
        CheckinEdits.setDays(&c, 0, Repeat(Repeat.weekly, [1, 2, 3, 4, 5]))
        XCTAssertNil(c.times[0].days)
        CheckinEdits.setDays(&c, 0, .everyDay)
        XCTAssertEqual(c.times[0].days, .everyDay)
    }

    func testPlacesAndRunsUpToTenOfEach() {
        var c = checkin()
        CheckinEdits.addPlaceEvent(&c)
        CheckinEdits.addRunEvent(&c)
        XCTAssertEqual(c.events.map(\.kind), [Trigger.arrive, Trigger.runEnd])
        XCTAssertEqual(c.events[1].minRunMinutes, 20)
        for _ in 0..<20 { CheckinEdits.addPlaceEvent(&c) }
        XCTAssertEqual(c.events.filter(\.isPlace).count, CheckinEdits.maxEvents)
        XCTAssertFalse(CheckinEdits.canAddPlace(c))
        XCTAssertTrue(CheckinEdits.canAddRun(c))
        CheckinEdits.setEvent(&c, 1, Trigger(kind: Trigger.runStart))
        XCTAssertEqual(c.events[1].kind, Trigger.runStart)
        CheckinEdits.setEvent(&c, 99, Trigger(kind: Trigger.leave))
        XCTAssertFalse(c.events.contains { $0.kind == Trigger.leave })
    }

    func testUnsharingFromTheOneWhoCouldDoItLetsAnyoneDoIt() {
        var c = checkin()
        CheckinEdits.setShared(&c, "jess", true)
        CheckinEdits.setShared(&c, "sam", true)
        c.assignee = "jess"
        CheckinEdits.setShared(&c, "sam", false)
        XCTAssertEqual(c.sharedWith, ["jess"])
        XCTAssertEqual(c.assignee, "jess")
        CheckinEdits.setShared(&c, "jess", false)
        XCTAssertTrue(c.sharedWith.isEmpty)
        XCTAssertEqual(c.assignee, "")
    }

    func testEmptyQuestionsAreDroppedOnLeaving() {
        var s = StepConfig(id: "q", kind: StepConfig.questions, questions: [Question(id: "a", text: "Slept?")])
        CheckinEdits.addQuestion(&s, id: "b")
        XCTAssertEqual(s.questions.map(\.id), ["a", "b"])
        CheckinEdits.dropEmptyQuestions(&s)
        XCTAssertEqual(s.questions.map(\.id), ["a"])
    }
}

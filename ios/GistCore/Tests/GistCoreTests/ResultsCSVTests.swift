import XCTest
@testable import GistCore

/// The results spreadsheet, the same columns and values as Gist for Android's.
final class ResultsCSVTests: XCTestCase {
    func testEveryResultIsARow() {
        let qs = [Question(id: "soda", text: "Did you have \"soda\"?"),
                  Question(id: "kg", text: "Weight", type: Question.number)]
        let wake = Checkin(id: "w", name: "Wake up", times: [AlarmTime(7, 0)],
                           steps: [StepConfig(id: "m", kind: StepConfig.math, mathCount: 1, mathLevel: 1)])
        let diet = Checkin(id: "d", name: "Diet, gist", times: [AlarmTime(21, 0)],
                           steps: [StepConfig(id: "q", kind: StepConfig.questions, questions: qs)])
        var data = GistData(checkins: [wake, diet])
        data.saveAnswers(day: "2026-11-02", checkinId: "d", time: "21:00", answers: ["soda": true], values: ["kg": "80.5"],
                         took: Took(start: 12, steps: 40))
        data.markDone(day: "2026-11-02", checkinId: "w", time: "07:00", early: true, took: Took(start: nil, steps: 9))
        data.markRang(day: "2026-11-01", checkinId: "w", time: "07:00")
        XCTAssertEqual(ResultsCSV.make(data), """
        date,time,check-in,status,early,getting started (s),doing it (s),"Did you have ""soda""?","Weight"
        2026-11-01,07:00,"Wake up",missed,,,,,
        2026-11-02,07:00,"Wake up",done,yes,,9,,
        2026-11-02,21:00,"Diet, gist",answered,,12,40,yes,"80.5"

        """)
    }

    func testNothingLoggedIsJustTheHeader() {
        XCTAssertEqual(ResultsCSV.make(GistData(checkins: [])), "date,time,check-in,status,early,getting started (s),doing it (s)\n")
    }
}

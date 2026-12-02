import XCTest
@testable import GistCore

/// Doing a check-in: its steps, math, scanning (and "Can't scan?"), questions, picking today's
/// tasks, how long it took, and what's logged. The Android app's CheckingInTest (android/core).
final class CheckingInTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)
    private let day = "2027-01-15"
    private let yes = Question(id: "q1", text: "Exercised?", yesIsGood: true)
    private let weight = Question(id: "w", text: "Weight", type: Question.number)
    private let note = Question(id: "n", text: "Note", type: Question.text)

    override func setUp() {
        super.setUp()
        let now = start
        GistData.clock = { now }
    }

    override func tearDown() {
        GistData.clock = { Date() }
        super.tearDown()
    }

    /// Problems with a known answer: 1 + level.
    private func problem(_ level: Int) -> MathGen.Problem { MathGen.Problem(text: "\(level) + 1", answer: level + 1) }

    private func checkin(_ id: String = "c", _ steps: [StepConfig] = [], commitment: String = Checkin.strict) -> Checkin {
        Checkin(id: id, name: id, steps: steps, commitment: commitment)
    }

    private func math(_ count: Int = 2, level: Int = 1) -> StepConfig { StepConfig(id: "m", kind: StepConfig.math, mathCount: count, mathLevel: level) }
    private func scan(_ code: String? = "SINK") -> StepConfig { StepConfig(id: "s", kind: StepConfig.scan, scanCode: code, scanLabel: "Sink") }
    private func questions(_ qs: Question...) -> StepConfig { StepConfig(id: "q", kind: StepConfig.questions, questions: qs) }
    private func pick(_ count: Int) -> StepConfig { StepConfig(id: "p", kind: StepConfig.pickTasks, pickCount: count) }

    private func run(_ c: Checkin, _ data: GistData, practice: Bool = false, early: Bool = false, canScan: Bool = true) -> CheckingIn {
        CheckingIn(Pending(checkinId: c.id, day: day, time: "12:00", practice: practice), early: early, data: data,
                   canScan: canScan, makeProblem: problem)
    }

    func testTheStepsAreTheCheckinsInOrder() {
        let c = checkin("c", [math(), scan(), questions(yes)])
        let r = run(c, GistData(checkins: [c]))
        XCTAssertEqual(r.steps, [.math(count: 2, level: 1, note: nil), .scan(label: "Sink", code: "SINK"), .questions([yes])])
        XCTAssertEqual(r.step, .math(count: 2, level: 1, note: nil))
        // Without a camera, or a code, a scan is very hard math.
        let noCamera = run(c, GistData(checkins: [c]), canScan: false)
        guard case let .math(count, level, note) = noCamera.steps[1] else { return XCTFail() }
        XCTAssertEqual(count, Scan.fallbackProblems)
        XCTAssertEqual(level, Scan.fallbackLevel)
        XCTAssertTrue(note?.contains("can't scan") == true)
        // No steps: nothing to show but Done.
        XCTAssertTrue(run(checkin("plain"), GistData(checkins: [checkin("plain")])).done)
    }

    func testAPickStepIsLeftOutWithNothingToPick() {
        var on = Library.task(newId: "t1")
        on.enabled = true
        let c = checkin("c", [pick(1)])
        XCTAssertTrue(run(c, GistData(checkins: [c, on])).steps.isEmpty)
        var backlog = Library.task(newId: "b1")
        backlog.enabled = false
        XCTAssertEqual(run(c, GistData(checkins: [c, backlog])).steps, [.pick(count: 1)])
    }

    func testMathTakesEachProblemRightAndAWrongAnswerGetsANewOne() {
        let c = checkin("c", [math(2, level: 1), questions(yes)])
        var r = run(c, GistData(checkins: [c]))
        XCTAssertEqual(r.problemCount, 2)
        XCTAssertEqual(r.answer("  "), .empty)
        XCTAssertEqual(r.answer("7"), .wrong)
        XCTAssertEqual(r.solved, 0)
        XCTAssertEqual(r.answer("2"), .nextProblem)
        XCTAssertEqual(r.solved, 1)
        XCTAssertEqual(r.answer(" 2 "), .stepDone)
        XCTAssertEqual(r.step, .questions([yes]))
        XCTAssertEqual(r.solved, 0)
    }

    func testAScanTakesTheRegisteredCodeOrHardMathInstead() {
        let c = checkin("c", [scan("036000291452"), math()])
        var r = run(c, GistData(checkins: [c]))
        XCTAssertFalse(r.scanned("KITCHEN"))
        XCTAssertEqual(r.stepIndex, 0)
        XCTAssertTrue(r.scanned("0036000291452"), "the same UPC as a 13-digit EAN")
        XCTAssertEqual(r.stepIndex, 1)

        var stuck = run(c, GistData(checkins: [c]))
        stuck.useScanFallback()
        XCTAssertTrue(stuck.scanFallback)
        XCTAssertFalse(stuck.scanned("036000291452"), "math now")
        XCTAssertEqual(stuck.problemCount, Scan.fallbackProblems)
        XCTAssertEqual(stuck.problem.answer, Scan.fallbackLevel + 1)
        for _ in 1..<Scan.fallbackProblems { XCTAssertEqual(stuck.answer("\(Scan.fallbackLevel + 1)"), .nextProblem) }
        XCTAssertEqual(stuck.answer("\(Scan.fallbackLevel + 1)"), .stepDone)
        XCTAssertFalse(stuck.scanFallback)
    }

    func testQuestionsMustAllBeAnsweredAndANumberMustBeOne() {
        let c = checkin("c", [questions(yes, weight, note)])
        var data = GistData(checkins: [c])
        var r = run(c, data)
        let qs = [yes, weight, note]
        XCTAssertEqual(r.survey(qs), CheckingIn.SurveyState(left: 1, badNumber: false))
        r.answers["q1"] = true
        XCTAssertTrue(r.survey(qs).canSubmit, "typed ones are optional")
        r.values["w"] = "eighty"
        XCTAssertFalse(r.survey(qs).canSubmit)
        XCTAssertTrue(r.survey(qs).badNumber)
        r.values["w"] = " 1,50 "
        r.nextStep()
        XCTAssertTrue(r.done)
        r.complete(data: &data)
        let s = data.result(day: day, checkinId: "c", time: "12:00")
        XCTAssertEqual(s?.status, SlotResult.answered)
        XCTAssertEqual(s?.answers, ["q1": true])
        XCTAssertEqual(s?.values, ["w": "1.5", "n": ""], "cleaned; empty kept as asked")
    }

    func testHowLongItTookFromTheRingAndFromStarting() {
        let c = checkin("c")
        var data = GistData(checkins: [c])
        let rang = Int(start.timeIntervalSince1970 * 1000)
        data.markRang(day: day, checkinId: "c", time: "12:00", at: rang)
        var r = run(c, data)
        r.begin(at: start.addingTimeInterval(90))
        r.begin(at: start.addingTimeInterval(120)) // only the first counts
        r.complete(data: &data, now: start.addingTimeInterval(135))
        XCTAssertEqual(data.result(day: day, checkinId: "c", time: "12:00")?.took, Took(start: 90, steps: 45))
        XCTAssertEqual(data.result(day: day, checkinId: "c", time: "12:00")?.status, SlotResult.done)
    }

    func testATestRingLogsNothing() {
        let c = checkin("c", [questions(yes)])
        var data = GistData(checkins: [c])
        var r = run(c, data, practice: true)
        r.answers["q1"] = true
        r.nextStep()
        r.complete(data: &data)
        XCTAssertNil(data.result(day: day, checkinId: "c", time: "12:00"))
        CheckingIn.dismissed(r.pending, early: false, data: &data)
        XCTAssertNil(data.result(day: day, checkinId: "c", time: "12:00"))
    }

    func testEarlyIsLoggedAsEarly() {
        let c = checkin("c")
        var data = GistData(checkins: [c])
        run(c, data, early: true).complete(data: &data)
        XCTAssertEqual(data.result(day: day, checkinId: "c", time: "12:00")?.early, true)
    }

    func testOnlyASoftOneThatRangIsLoggedDismissed() {
        let soft = checkin("s", commitment: Checkin.soft)
        let strict = checkin("c")
        var data = GistData(checkins: [soft, strict])
        CheckingIn.dismissed(Pending(checkinId: "s", day: day, time: "12:00"), early: true, data: &data)
        XCTAssertNil(data.result(day: day, checkinId: "s", time: "12:00"), "not now: nothing")
        CheckingIn.dismissed(Pending(checkinId: "c", day: day, time: "12:00"), early: false, data: &data)
        XCTAssertNil(data.result(day: day, checkinId: "c", time: "12:00"))
        CheckingIn.dismissed(Pending(checkinId: "s", day: day, time: "12:00"), early: false, data: &data)
        XCTAssertEqual(data.result(day: day, checkinId: "s", time: "12:00")?.status, SlotResult.dismissed)
    }

    func testPickingTodaysTasksTurnsThemOn() {
        var backlog = (1...3).map { i -> Checkin in
            var t = Library.task(newId: "b\(i)")
            t.enabled = false
            return t
        }
        let c = checkin("c", [pick(2)])
        backlog.append(c)
        var data = GistData(checkins: backlog)
        var r = run(c, data)
        r.picked = ["b3", "b1", "gone"]
        XCTAssertEqual(r.addPicked(data: &data), ["b1", "b3"])
        XCTAssertTrue(data.checkin("b1")!.enabled)
        XCTAssertFalse(data.checkin("b2")!.enabled)
        XCTAssertTrue(r.picked.isEmpty)
        XCTAssertTrue(r.done)
        // A test ring changes nothing.
        var test = run(c, data, practice: true)
        test.picked = ["b2"]
        XCTAssertEqual(test.addPicked(data: &data), [])
        XCTAssertFalse(data.checkin("b2")!.enabled)
    }
}

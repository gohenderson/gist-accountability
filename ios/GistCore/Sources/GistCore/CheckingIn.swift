import Foundation

/// One check-in being done full screen: ringing, a test ring, or "Do it now" (early). Its steps
/// in order, where you are in them, the answers so far, and what's logged at the end. The
/// screen (RunView) shows the current step and calls these as you go. The same rules as the
/// Android app's CheckingIn (android/core).
public struct CheckingIn {
    /// A step as the screen shows it. A scan step that can't work here (no code registered, or
    /// no camera scanning on this device) is very hard math, with a [note] saying why.
    public enum Step: Equatable {
        case math(count: Int, level: Int, note: String?)
        case scan(label: String, code: String)
        case questions([Question])
        /// Have [count] active tasks: pick the rest from the backlog.
        case pick(count: Int)
    }

    /// What an answer to a math problem did.
    public enum MathResult: Equatable {
        case empty, wrong, nextProblem, stepDone
    }

    /// Where answering questions stands: yes/no ones still unanswered, and a number that isn't one.
    public struct SurveyState: Equatable {
        public let left: Int
        public let badNumber: Bool
        public var canSubmit: Bool { left == 0 && !badNumber }

        public init(left: Int, badNumber: Bool) {
            self.left = left
            self.badNumber = badNumber
        }
    }

    public let pending: Pending
    /// Done now, ahead of its ring (which then stays quiet).
    public let early: Bool
    /// Its steps, worked out once when it opens (picking tasks mustn't make its own step vanish).
    public let steps: [Step]
    public private(set) var stepIndex = 0
    /// Math problems solved in this step.
    public private(set) var solved = 0
    /// The math problem on screen.
    public private(set) var problem: MathGen.Problem
    /// This scan step gave way to math ("Can't scan?").
    public private(set) var scanFallback = false
    /// Yes/no answers so far, by question.
    public var answers: [String: Bool] = [:]
    /// Typed answers (number and text questions), as typed.
    public var values: [String: String] = [:]
    /// Backlog tasks ticked on a pick-tasks step.
    public var picked: Set<String> = []
    /// When the steps began (Start check-in, or the steps opening): for how long it took.
    public private(set) var startedAt: Date?

    private let makeProblem: (Int) -> MathGen.Problem

    /// [pending] on screen, from [data]: its steps (a pick step is left out when there's nothing
    /// to pick). [canScan]: this device can scan codes.
    public init(_ pending: Pending, early: Bool, data: GistData, canScan: Bool,
                makeProblem: @escaping (Int) -> MathGen.Problem = { MathGen.make($0) }) {
        self.pending = pending
        self.early = early
        self.makeProblem = makeProblem
        let c = data.checkin(pending.checkinId)
        steps = (c?.activeSteps ?? []).filter { s in
            s.kind != StepConfig.pickTasks || data.tasksToPick(s.pickCount) > 0
        }.map { s in
            switch s.kind {
            case StepConfig.pickTasks: return .pick(count: s.pickCount)
            case StepConfig.math: return .math(count: s.mathCount, level: s.mathLevel, note: nil)
            case StepConfig.scan:
                if let code = s.scanCode, !code.isEmpty, canScan { return .scan(label: s.scanLabel, code: code) }
                let why = canScan ? "No code is set up for this scan" : "This device can't scan codes"
                return .math(count: Scan.fallbackProblems, level: Scan.fallbackLevel,
                             note: "\(why): \(Scan.fallbackProblems) very hard problems instead.")
            default: return .questions(s.questions)
            }
        }
        problem = makeProblem(2)
        problem = makeProblem(level)
    }

    /// The step on screen, or nil once they're all done.
    public var step: Step? { stepIndex < steps.count ? steps[stepIndex] : nil }

    /// Past the last step.
    public var done: Bool { stepIndex >= steps.count }

    /// The steps are showing (Start check-in, or nothing to open on): how long it took counts from [now].
    public mutating func begin(at now: Date = GistData.clock()) {
        if startedAt == nil { startedAt = now }
    }

    /// On to the next step. True when that was the last.
    @discardableResult
    public mutating func nextStep() -> Bool {
        stepIndex += 1
        scanFallback = false
        solved = 0
        problem = makeProblem(level)
        return done
    }

    // MARK: Math

    /// How hard the problems on screen are.
    public var level: Int {
        switch step {
        case let .math(_, level, _): return level
        case .scan: return Scan.fallbackLevel
        default: return 2
        }
    }

    /// How many problems this step has.
    public var problemCount: Int {
        switch step {
        case let .math(count, _, _): return count
        case .scan where scanFallback: return Scan.fallbackProblems
        default: return 0
        }
    }

    /// [entered] for the problem on screen. Each answer gets a new problem; the step's last
    /// right one moves on.
    public mutating func answer(_ entered: String) -> MathResult {
        let text = entered.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty, problemCount > 0 else { return .empty }
        guard Int(text) == problem.answer else {
            problem = makeProblem(level)
            return .wrong
        }
        solved += 1
        if solved >= problemCount {
            nextStep()
            return .stepDone
        }
        problem = makeProblem(level)
        return .nextProblem
    }

    // MARK: Scanning

    /// A scanned [code]: right for the scan step on screen (then on to the next step)?
    public mutating func scanned(_ code: String) -> Bool {
        guard case let .scan(_, registered) = step, !scanFallback, Scan.matches(registered, code) else { return false }
        nextStep()
        return true
    }

    /// "Can't scan?": this scan step becomes very hard math.
    public mutating func useScanFallback() {
        guard case .scan = step else { return }
        scanFallback = true
        solved = 0
        problem = makeProblem(level)
    }

    // MARK: Questions

    public func survey(_ questions: [Question]) -> SurveyState {
        SurveyState(
            left: questions.filter { !$0.takesValue && answers[$0.id] == nil }.count,
            badNumber: questions.contains { q in
                q.type == Question.number && !(values[q.id] ?? "").trimmingCharacters(in: .whitespaces).isEmpty
                    && Question.cleanNumber(values[q.id] ?? "") == nil
            })
    }

    // MARK: Picking today's tasks

    /// The ticked tasks still in the backlog go on today's list (not on a test). The ids turned
    /// on. Then on to the next step.
    public mutating func addPicked(data: inout GistData) -> [String] {
        let chosen = picked.intersection(data.backlog.map(\.id))
        picked = []
        nextStep()
        guard !pending.practice else { return [] }
        for id in chosen { data.update(id) { if $0.inBacklog { $0.enabled = true } } }
        return chosen.sorted()
    }

    // MARK: Finishing

    /// The steps are done: logs them in [data] (nothing for a test), and how long it took. A
    /// check-in without questions is done; one with questions logs its answers, every typed
    /// question cleaned, "" when left empty.
    public func complete(data: inout GistData, now: Date = GistData.clock()) {
        guard !pending.practice, let c = data.checkin(pending.checkinId) else { return }
        let nowMs = Int(now.timeIntervalSince1970 * 1000)
        let took = data.took(day: pending.day, checkinId: pending.checkinId, time: pending.time,
                             startedAt: startedAt.map { Int($0.timeIntervalSince1970 * 1000) } ?? nowMs, doneAt: nowMs)
        if c.questions.isEmpty {
            data.markDone(day: pending.day, checkinId: pending.checkinId, time: pending.time, early: early, took: took)
            return
        }
        var typed: [String: String] = [:]
        for q in c.questions where q.takesValue {
            let v = (values[q.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            typed[q.id] = q.type == Question.number ? (Question.cleanNumber(v) ?? "") : v
        }
        data.saveAnswers(day: pending.day, checkinId: pending.checkinId, time: pending.time, answers: answers,
                         early: early, values: typed, took: took)
    }

    /// Closed without the steps (a soft one dismissed, a test ended, "Not now"): a soft one that
    /// rang is logged as dismissed (a soft result, so no stats).
    public static func dismissed(_ pending: Pending, early: Bool, data: inout GistData) {
        guard !pending.practice, !early, data.checkin(pending.checkinId)?.isSoft == true else { return }
        data.markDismissed(day: pending.day, checkinId: pending.checkinId, time: pending.time)
    }
}

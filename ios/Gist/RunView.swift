import GistCore
import SwiftUI

/// A check-in being done: its steps, one after another, full screen. A strict one can't be
/// closed until they're done (and keeps re-ringing until then); a soft one can be dismissed;
/// a test can be ended.
struct RunView: View {
    @Environment(AppModel.self) private var model
    let request: RunRequest

    /// The steps, where you are and the answers (GistCore), worked out once when it opens
    /// (picking tasks mustn't make its own step vanish).
    @State private var run: CheckingIn?
    @State private var input = ""
    @State private var wrong = false
    @FocusState private var answerFocused: Bool
    @State private var canFallback = false
    @State private var wrongCode = false
    /// Past the opening screen (background and caption), into the steps.
    @State private var started = false

    typealias RunStep = CheckingIn.Step

    private var checkin: Checkin? { model.checkin(request.pending.checkinId) }

    /// The check-in on screen (made from the model's data until it's opened).
    private var current: CheckingIn {
        run ?? CheckingIn(request.pending, early: request.early, data: model.data, canScan: CodeScanner.supported)
    }

    private func mutate(_ change: (inout CheckingIn) -> Void) {
        var r = current
        change(&r)
        run = r
    }

    private var steps: [RunStep] { current.steps }
    private var index: Int { current.stepIndex }
    private var scanFallback: Bool { current.scanFallback }
    private var answers: [String: Bool] { current.answers }
    private var values: [String: String] { current.values }

    /// Does it open on a screen with its background or caption first (like Android's
    /// ringing screen)?
    private var hasOpening: Bool {
        guard let c = checkin else { return false }
        let media = c.background.hasMedia && MediaStore.ready(c.id, c.background)
        return media || !c.background.caption.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        Group {
            if hasOpening && !started {
                opening
            } else {
                stepsScreen.onAppear { mutate { $0.begin() } }
            }
        }
        .onAppear { if run == nil { run = current } }
    }

    /// The background full screen, with the time, name and caption at the top and one big
    /// Start check-in button at the bottom, out of the picture's way.
    private var opening: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let c = checkin {
                BackgroundMedia(checkin: c).ignoresSafeArea()
            }
            LinearGradient(colors: [.black.opacity(0.65), .black.opacity(0.1), .black.opacity(0.65)],
                           startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
            VStack(alignment: .leading, spacing: 10) {
                if request.pending.practice {
                    Text("TEST RING · NOTHING IS LOGGED").font(.caption.bold()).foregroundStyle(.orange)
                }
                Text(TimeText.of(request.pending.time)).font(.system(size: 56, weight: .bold)).foregroundStyle(.white)
                if let profileName {
                    Text(profileName).font(.headline).foregroundStyle(.white.opacity(0.8))
                        .accessibilityIdentifier("alarm-profile")
                }
                Text(checkin?.name ?? "Check-in").font(.title.bold()).foregroundStyle(.white)
                if let caption = checkin?.background.caption, !caption.isEmpty {
                    Text(caption).font(.title2.bold()).foregroundStyle(.white)
                        .accessibilityIdentifier("caption")
                }
                Spacer()
                Button {
                    mutate { $0.begin() }
                    withAnimation { started = true }
                } label: {
                    Text(steps.isEmpty ? "Continue" : "Start check-in")
                        .font(.title3.bold())
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("start-checkin")
                footer.tint(.white)
            }
            .padding(24)
            .frame(maxWidth: 640)
        }
    }

    private var stepsScreen: some View {
        VStack(alignment: .leading, spacing: 16) {
            header
            if index < steps.count {
                Text("Step \(index + 1) of \(steps.count)").font(.footnote).foregroundStyle(Theme.muted)
                stepView(steps[index])
            } else {
                Spacer()
                Button {
                    model.finish(request, current)
                } label: {
                    Text(steps.isEmpty ? "Dismiss" : "Done").frame(maxWidth: .infinity).padding(.vertical, 12)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("finish")
            }
            Spacer(minLength: 0)
            footer
        }
        .padding(20)
        .frame(maxWidth: 640) // readable on an iPad
        .frame(maxWidth: .infinity)
        .background(Theme.surfaceVariant.opacity(0.6).ignoresSafeArea())
        .onAppear { resetMath() }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 4) {
            if request.pending.practice {
                Text("TEST RING · NOTHING IS LOGGED").font(.caption.bold()).foregroundStyle(.orange)
            } else if request.early {
                Text("DOING IT EARLY · THAT ALARM WON'T RING").font(.caption.bold()).foregroundStyle(Theme.primaryColor)
            }
            if let profileName {
                Text(profileName).font(.headline).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("alarm-profile")
            }
            Text(checkin?.name ?? "Check-in").font(.largeTitle.bold())
            Text(TimeText.of(request.pending.time)).foregroundStyle(Theme.muted)
        }
    }

    /// Which profile it's from, when you have several (it may not be the one you're on).
    private var profileName: String? {
        let session = ProfileSession.shared
        return session.several ? session.profiles.first { $0.id == model.profile }?.name : nil
    }

    @ViewBuilder private var footer: some View {
        if request.pending.practice {
            Button("End test") { model.dismiss(request) }
                .frame(maxWidth: .infinity)
                .accessibilityIdentifier("end-test")
        } else if request.early || checkin?.isSoft == true || checkin == nil {
            Button(request.early ? "Not now" : "Dismiss without the check-in") { model.dismiss(request) }
                .frame(maxWidth: .infinity)
                .accessibilityIdentifier("dismiss")
        }
    }

    // MARK: Steps

    @ViewBuilder private func stepView(_ step: RunStep) -> some View {
        switch step {
        case .scan where scanFallback:
            mathView(count: Scan.fallbackProblems, note: "Instead of the scan: \(Scan.fallbackProblems) very hard problems.")
        case let .scan(label, code):
            VStack(alignment: .leading, spacing: 14) {
                Text(label.isEmpty ? "Scan the code" : "Go to \(label) and scan the code").font(.title3)
                let at = index
                ScannerPanel { scanned in
                    guard index == at, !scanFallback else { return }
                    var r = current
                    if r.scanned(scanned) {
                        run = r
                        wrongCode = false
                        afterStep()
                    } else {
                        wrongCode = true
                    }
                }
                .id(index)
                if wrongCode {
                    Text("That's a different code.").foregroundStyle(Theme.bad)
                }
                if canFallback {
                    Button("Can't scan? Solve \(Scan.fallbackProblems) very hard problems instead") {
                        mutate { $0.useScanFallback() }
                        resetMath()
                    }
                    .accessibilityIdentifier("scan-fallback")
                }
            }
            .task(id: index) {
                try? await Task.sleep(for: .seconds(Scan.fallbackAfter))
                if !Task.isCancelled { canFallback = true }
            }
        case let .math(count, _, note):
            mathView(count: count, note: note)
        case let .questions(questions):
            questionsView(questions)
        case let .pick(count):
            pickView(count: count)
        }
    }

    /// Pick today's tasks: tick the difference between [count] and the active tasks, from
    /// the backlog; they turn on and show on the start page.
    @ViewBuilder private func pickView(count: Int) -> some View {
        let backlog = model.data.backlog
        let active = model.data.activeTasks.count
        let need = model.data.tasksToPick(count)
        let chosen = current.picked.intersection(backlog.map { $0.id })
        let left = need - chosen.count
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if need == 0 {
                    Text(count <= active ? "You already have \(active) active tasks." : "Your backlog is empty: nothing to pick today.")
                        .font(.title3)
                    Button {
                        mutate { $0.nextStep() }
                        afterStep()
                    } label: {
                        Text("Continue").frame(maxWidth: .infinity).padding(.vertical, 8)
                    }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("pick-continue")
                } else {
                    let more = active == 0 ? "" : " more"
                    Text(need == 1 ? "Pick 1\(more) task to do today" : "Pick \(need)\(more) tasks to do today")
                        .font(.title2.bold())
                    Text((active == 0 ? "" : "You have \(active) active already. ") +
                         (backlog.count > need ? "From your backlog of \(backlog.count). They'll show on your start page."
                                               : "That's your whole backlog. They'll show on your start page."))
                        .font(.footnote).foregroundStyle(Theme.muted)
                    ForEach(backlog) { t in
                        let on = chosen.contains(t.id)
                        Button {
                            mutate { if on { $0.picked.remove(t.id) } else { $0.picked.insert(t.id) } }
                        } label: {
                            HStack(alignment: .firstTextBaseline, spacing: 12) {
                                Image(systemName: on ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(on ? Theme.primaryColor : Theme.muted)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(t.name).font(.title3)
                                    let detail = [t.category, Checkin.timeCommitmentName(t.timeCommitment) ?? ""].filter { !$0.isEmpty }
                                    if !detail.isEmpty {
                                        Text(detail.joined(separator: " · ")).font(.footnote).foregroundStyle(Theme.muted)
                                    }
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(12)
                            .background(on ? Theme.primaryContainer : Theme.surface, in: RoundedRectangle(cornerRadius: 12))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("pick:\(t.id)")
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                    Button {
                        var r = current
                        model.pickTasks(&r)
                        run = r
                        afterStep()
                    } label: {
                        Text(left > 0 ? "Pick \(left) more" : left < 0 ? "Untick \(-left)"
                             : request.pending.practice ? "Done (test: nothing changes)" : "Add to today")
                            .frame(maxWidth: .infinity).padding(.vertical, 8)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(left != 0)
                    .accessibilityIdentifier("pick-go")
                }
            }
        }
    }

    private func mathView(count: Int, note: String?) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            if let note { Text(note).font(.footnote).foregroundStyle(Theme.muted) }
            Text("Problem \(min(current.solved + 1, count)) of \(count)").foregroundStyle(Theme.muted)
            Text(current.problem.text)
                .font(.system(size: 40, weight: .bold, design: .rounded))
                .minimumScaleFactor(0.5)
                .lineLimit(1)
                .accessibilityIdentifier("math-problem")
                #if DEBUG
                .accessibilityValue(String(current.problem.answer)) // so UI tests can solve it
                #endif
            TextField("Answer", text: $input)
                .keyboardType(.numberPad)
                .font(.title)
                .textFieldStyle(.roundedBorder)
                .focused($answerFocused)
                .accessibilityIdentifier("math-answer")
            if wrong {
                Text("Not quite. Here's a new one.").foregroundStyle(Theme.bad)
            }
            Button {
                check()
            } label: {
                Text("Check").frame(maxWidth: .infinity).padding(.vertical, 8)
            }
            .buttonStyle(.borderedProminent)
            .disabled(input.isEmpty)
            .accessibilityIdentifier("math-check")
        }
        .onAppear { answerFocused = true }
    }

    @ViewBuilder private func questionsView(_ questions: [Question]) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                ForEach(questions) { q in
                    VStack(alignment: .leading, spacing: 8) {
                        Text(q.text).font(.title3)
                        if q.takesValue {
                            TextField(q.type == Question.number ? "A number (optional)" : "Your answer (optional)",
                                      text: Binding(get: { values[q.id] ?? "" }, set: { v in mutate { $0.values[q.id] = v } }),
                                      axis: q.type == Question.text ? .vertical : .horizontal)
                                .keyboardType(q.type == Question.number ? .decimalPad : .default)
                                .font(.title3)
                                .textFieldStyle(.roundedBorder)
                                .accessibilityIdentifier("q:\(q.id):value")
                            Text("Leave it empty if you can't answer: that counts as off track.")
                                .font(.footnote).foregroundStyle(Theme.muted)
                        } else {
                            HStack {
                                answerButton(q, true)
                                answerButton(q, false)
                            }
                        }
                    }
                }
                let state = current.survey(questions)
                let left = state.left
                let badNumber = state.badNumber
                Button {
                    mutate { $0.nextStep() }
                    afterStep()
                } label: {
                    Text(left > 0 ? "\(left) left to answer" : badNumber ? "Fix the number" : "Submit")
                        .frame(maxWidth: .infinity).padding(.vertical, 8)
                }
                .buttonStyle(.borderedProminent)
                .disabled(left > 0 || badNumber)
                .accessibilityIdentifier("submit")
            }
        }
    }

    private func answerButton(_ q: Question, _ value: Bool) -> some View {
        let chosen = answers[q.id] == value
        return Button {
            mutate { $0.answers[q.id] = value }
        } label: {
            Text(value ? "Yes" : "No")
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
                .background(chosen ? Theme.primaryContainer : Theme.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(chosen ? Theme.primaryColor : Theme.outline, lineWidth: chosen ? 2 : 1))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("q:\(q.id):\(value ? "yes" : "no")")
    }

    private func check() {
        var r = current
        let result = r.answer(input)
        run = r
        switch result {
        case .empty: return
        case .wrong: wrong = true
        case .nextProblem: wrong = false
        case .stepDone:
            wrong = false
            afterStep()
            return
        }
        input = ""
    }

    /// After a step: the screen's own state starts over; past the last step, it's logged.
    private func afterStep() {
        canFallback = false
        wrongCode = false
        resetMath()
        if current.done && !steps.isEmpty {
            model.finish(request, current)
        }
    }

    private func resetMath() {
        input = ""
        wrong = false
    }
}

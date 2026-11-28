import GistCore
import SwiftUI

/// "Ring in…" on a check-in's page: a time that rings once, a while from now ([QuickTime]).
struct RingInButton: View {
    @Environment(AppModel.self) private var model
    let checkinId: String
    /// After a time was added (the page reads the check-in again).
    var added: () -> Void = {}
    @State private var picking = false
    @State private var other = false

    var body: some View {
        Button {
            picking = true
        } label: {
            Label("Ring in…", systemImage: "timer")
        }
        .accessibilityLabel("Ring in a few minutes, once")
        .accessibilityIdentifier("ring-in")
        .confirmationDialog("Ring once, in…", isPresented: $picking, titleVisibility: .visible) {
            ForEach(QuickTime.choices, id: \.self) { m in
                Button(label(m)) { add(m) }
                    .accessibilityIdentifier("ring-in:\(m)")
            }
            Button("Other…") { other = true }
                .accessibilityIdentifier("ring-in:other")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Adds a time that rings once. Times like this that have passed are cleared.")
        }
        .otherMinutesAlert(isPresented: $other) { add($0) }
    }

    private func label(_ m: Int) -> String {
        let at = TimeText.of(QuickTime.at(m))
        return "In \(QuickTime.text(m)) · at \(at)" + (m == model.quickMinutes ? " (last time)" : "")
    }

    private func add(_ m: Int) {
        let t = model.ringIn(checkinId, minutes: m)
        added()
        model.notice = AppModel.ringInSaid(m, t)
    }
}

/// Checked in, from a one-off time: ring again in a while? The last interval picked is first
/// (30 minutes to start with); Done closes. (Android's "Ring again" screen.)
struct RingAgainSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let checkin: Checkin
    @State private var other = false

    var body: some View {
        let last = model.quickMinutes
        let others = Array(QuickTime.choices.filter { $0 != last && $0 >= 10 }.prefix(4))
        VStack(alignment: .leading, spacing: 12) {
            Label("Checked in", systemImage: "checkmark.circle.fill")
                .font(.title.bold())
                .foregroundStyle(Theme.good)
                .accessibilityIdentifier("again-title")
            Text(checkin.name).font(.title3.bold())
            Text("Ring again?").foregroundStyle(Theme.muted)
            Spacer(minLength: 0)
            Button {
                ring(last)
            } label: {
                Text("Again in \(QuickTime.text(last))").frame(maxWidth: .infinity).padding(.vertical, 6)
            }
            .buttonStyle(.borderedProminent)
            .accessibilityIdentifier("again:\(last)")
            HStack(spacing: 6) {
                ForEach(others, id: \.self) { m in
                    Button { ring(m) } label: {
                        Text(QuickTime.text(m)).lineLimit(1).minimumScaleFactor(0.7).frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("again:\(m)")
                }
            }
            Button { other = true } label: {
                Text("Other…").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .accessibilityIdentifier("again-other")
            Button("Done") { dismiss() }
                .frame(maxWidth: .infinity)
                .accessibilityIdentifier("again-close")
        }
        .padding(24)
        .otherMinutesAlert(isPresented: $other) { ring($0) }
    }

    private func ring(_ m: Int) {
        let t = model.ringIn(checkin.id, minutes: m)
        let said = AppModel.ringInSaid(m, t)
        dismiss()
        Task {
            try? await Task.sleep(for: .milliseconds(700))
            model.notice = said
        }
    }
}

extension View {
    /// "In how many minutes?" (1 to a day), then [pick].
    func otherMinutesAlert(isPresented: Binding<Bool>, pick: @escaping (Int) -> Void) -> some View {
        modifier(OtherMinutesAlert(isPresented: isPresented, pick: pick))
    }
}

private struct OtherMinutesAlert: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var isPresented: Bool
    let pick: (Int) -> Void
    @State private var text = ""

    func body(content: Content) -> some View {
        content.alert("In how many minutes?", isPresented: $isPresented) {
            TextField("Minutes", text: $text)
                .keyboardType(.numberPad)
                .accessibilityIdentifier("quick-other-minutes")
            Button("Set") {
                let m = Int(text.trimmingCharacters(in: .whitespaces))
                text = ""
                if let m, (1...QuickTime.maxMinutes).contains(m) {
                    pick(m)
                } else {
                    model.notice = "Between 1 and \(QuickTime.maxMinutes) minutes."
                }
            }
            Button("Cancel", role: .cancel) { text = "" }
        }
    }
}

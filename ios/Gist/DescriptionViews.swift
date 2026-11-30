import GistCore
import SwiftUI

/// A description, full screen, as on Android: easier to read and edit than the box on the edit
/// page. Editing: the text fills the page and scrolls, above the keyboard; **Done** keeps the
/// changes, **Cancel** drops them (asking first if there are any).
struct DescriptionEditor: View {
    let title: String
    let original: String
    let done: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var asking = false
    @FocusState private var focused: Bool

    init(title: String, text: String, done: @escaping (String) -> Void) {
        self.title = title
        original = text
        self.done = done
        _text = State(initialValue: text)
    }

    private var changed: Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines) != original.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        NavigationStack {
            TextEditor(text: $text)
                .font(.body)
                .focused($focused)
                .scrollIndicators(.visible)
                .padding(.horizontal, 12)
                .accessibilityIdentifier("description-text")
                .navigationTitle(title.isEmpty ? "Description" : title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { if changed { asking = true } else { dismiss() } }
                            .accessibilityIdentifier("description-cancel")
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") {
                            done(text.trimmingCharacters(in: .whitespacesAndNewlines))
                            dismiss()
                        }
                        .accessibilityIdentifier("description-done")
                    }
                }
                .confirmationDialog("Drop your changes?", isPresented: $asking, titleVisibility: .visible) {
                    Button("Drop them", role: .destructive) { dismiss() }
                    Button("Keep editing", role: .cancel) {}
                }
        }
        .interactiveDismissDisabled(changed)
        .onAppear { focused = true }
    }
}

/// A description, full screen, to read (Show all on a card): it scrolls, and can be selected.
/// With [edit] (one of your notes), Edit opens it for editing.
struct DescriptionReader: View {
    let title: String
    let text: String
    var edit: (() -> Void)? = nil
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                let blank = text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                Text(blank ? "Nothing written yet." : text)
                    .font(.body)
                    .foregroundStyle(blank ? Theme.muted : Color.primary)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
                    .accessibilityIdentifier("description-text")
            }
            .scrollIndicators(.visible)
            .navigationTitle(title.isEmpty ? "Description" : title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if let edit {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Edit") {
                            dismiss()
                            edit()
                        }
                        .accessibilityIdentifier("description-edit")
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Close") { dismiss() }.accessibilityIdentifier("description-close")
                }
            }
        }
    }
}

/// A card's description: its first [lines] lines, and **Show all** (the whole of it, full
/// screen) when it doesn't fit in them.
struct CardDescription: View {
    @Environment(AppModel.self) private var model
    let title: String
    let text: String
    var lines = 4
    let id: String
    /// One of your notes: it can be edited from the full-screen view.
    var editId: String? = nil
    @State private var cut = false

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(text).font(.subheadline).lineLimit(lines)
                .accessibilityIdentifier("description:\(id)")
                .background {
                    // The whole text, unseen: taller than the few lines shown means it's cut short.
                    GeometryReader { shown in
                        Text(text).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                            .frame(width: shown.size.width)
                            .hidden()
                            .background(GeometryReader { full in
                                Color.clear
                                    .onAppear { cut = full.size.height > shown.size.height + 1 }
                                    .onChange(of: full.size.height) { _, h in cut = h > shown.size.height + 1 }
                            })
                    }
                    .hidden()
                }
            if cut {
                Button("Show all") { model.reading = Reading(title: title, text: text, editId: editId) }
                    .font(.subheadline)
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("show-all:\(id)")
            }
        }
    }
}

/// Something to read full screen (Show all, See: a note), shown by the start page.
struct Reading: Identifiable {
    let id = UUID()
    let title: String
    let text: String
    /// One of your notes: Edit opens its page.
    let editId: String?
}

/// "See: Laundry rules": the note a check-in points to, opened full screen (with [edit], one of
/// yours, it can be edited from there).
struct NoteLink: View {
    @Environment(AppModel.self) private var model
    let note: Checkin
    let id: String
    let editId: String?

    var body: some View {
        Button { model.reading = Reading(title: note.name, text: note.description, editId: editId) } label: {
            Label("See: \(note.name)", systemImage: "doc.text")
                .font(.subheadline)
        }
        .buttonStyle(.borderless)
        .accessibilityIdentifier("see-note:\(id)")
    }
}

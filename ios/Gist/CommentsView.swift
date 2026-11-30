import GistCore
import SwiftUI

/// The comments on a check-in, task or note (one of yours, or one a connection shares), as on
/// Android: oldest first, then a box to write one. Yours can be edited or deleted. Opening it
/// counts them as seen on this device.
struct CommentsView: View {
    @Environment(AppModel.self) private var model
    let thread: String
    @State private var draft = ""
    @State private var editing: Comment?
    @State private var editText = ""
    @State private var deleting: Comment?
    @FocusState private var writing: Bool
    @FocusState private var editorFocused: Bool

    var body: some View {
        let list = model.comments(on: thread)
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(model.commentTitle(thread)).font(.subheadline).foregroundStyle(Theme.muted)
                        .accessibilityIdentifier("comments-on")
                    if list.isEmpty {
                        Text("No comments yet.").foregroundStyle(Theme.muted).accessibilityIdentifier("no-comments")
                    }
                    ForEach(list) { c in row(c).id(c.id) }
                    Color.clear.frame(height: 1).id("end")
                }
                .padding(16)
                .frame(maxWidth: 720, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .onChange(of: list.count) { old, now in if now > old { withAnimation { proxy.scrollTo("end") } } }
        }
        .background(Theme.surfaceVariant.opacity(0.6).ignoresSafeArea())
        .safeAreaInset(edge: .bottom) { compose }
        .navigationTitle("Comments")
        .navigationBarTitleDisplayMode(.inline)
        .pageBar()
        .onAppear { model.sawComments(thread); model.syncSoon(after: 0) }
        .onChange(of: list.count) { _, _ in model.sawComments(thread) }
        .sheet(item: $editing) { c in
            NavigationStack {
                TextEditor(text: $editText)
                    .padding(.horizontal)
                    .focused($editorFocused)
                    .onAppear { editorFocused = true } // ready to type
                    .accessibilityIdentifier("comment-edit-text")
                    .navigationTitle("Edit comment")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { editing = nil } }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Save") {
                                model.editComment(c.id, editText)
                                editing = nil
                            }
                            .accessibilityIdentifier("comment-save")
                        }
                    }
            }
            .presentationDetents([.medium, .large])
        }
        .confirmationDialog("Delete this comment?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                            titleVisibility: .visible, presenting: deleting) { c in
            Button("Delete", role: .destructive) { model.deleteComment(c.id) }
                .accessibilityIdentifier("comment-delete-confirm")
        } message: { _ in
            Text("It goes for everyone who can see it.")
        }
    }

    private func row(_ c: Comment) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("\(c.mine ? "You" : (c.authorName.isEmpty ? "Someone" : c.authorName)) · \(TimeText.done(c.at))\(c.edited ? " · edited" : "")")
                .font(.footnote).foregroundStyle(Theme.muted)
                .accessibilityIdentifier("comment-by:\(c.id)")
            Text(c.text)
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("comment-text:\(c.id)")
            if c.mine {
                HStack {
                    Spacer()
                    Button("Edit") {
                        editText = c.text
                        editing = c
                    }
                    .accessibilityIdentifier("comment-edit:\(c.id)")
                    Button("Delete", role: .destructive) { deleting = c }
                        .accessibilityIdentifier("comment-delete:\(c.id)")
                }
                .font(.subheadline)
                .buttonStyle(.borderless)
            }
        }
        .card()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("comment:\(c.id)")
    }

    private var compose: some View {
        HStack(alignment: .bottom, spacing: 8) {
            TextField("Write a comment", text: $draft, axis: .vertical)
                .lineLimit(1...6)
                .textFieldStyle(.roundedBorder)
                .focused($writing)
                .accessibilityIdentifier("comment-new")
            Button("Send") {
                if model.addComment(thread, draft) != nil { draft = "" }
            }
            .buttonStyle(.borderedProminent)
            .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .accessibilityIdentifier("comment-send")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }
}

/// "💬 Comment", "💬 3" or "💬 3 · 1 new" on a card: opens [thread]'s comments.
struct CommentsButton: View {
    @Environment(AppModel.self) private var model
    let thread: String
    /// For its id: "comments:<key>".
    let key: String

    var body: some View {
        let (text, new) = model.commentsLabel(thread)
        Button { model.openComments = thread } label: {
            Text(text).fontWeight(new ? .semibold : .regular)
        }
        .buttonStyle(.borderless)
        .accessibilityIdentifier("comments:\(key)")
    }
}

import GistCore
import PhotosUI
import SwiftUI

/// A profile's round picture, or its first letter on a colored circle (as on Android).
struct ProfileAvatar: View {
    let profile: Profile
    var size: CGFloat = 30
    private var session: ProfileSession { .shared }

    var body: some View {
        let _ = session.pictureRevision
        Group {
            if let image = ProfilePictures.image(profile.id) {
                Image(uiImage: image).resizable().scaledToFill()
                    .accessibilityIdentifier("avatar-picture:\(profile.key)")
            } else {
                ZStack {
                    Circle().fill(Color(uiColor: Theme.ui(hex: Int(Profiles.palette[profile.colorIndex]))))
                    Text(profile.initial)
                        .font(.system(size: size * 0.45, weight: .medium))
                        .foregroundStyle(.white)
                        .accessibilityIdentifier("avatar-initial:\(profile.key)")
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
    }
}

/// The profile badge at the top right of every page: the profile you're on. Tap it to
/// switch profile, or make a new one.
struct ProfileBadge: View {
    private var session: ProfileSession { .shared }
    @State private var picking = false
    @State private var adding = false

    var body: some View {
        let p = session.currentProfile
        Button { picking = true } label: {
            ProfileAvatar(profile: p, size: 30)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Profile: \(p.name). Switch profile")
        .accessibilityValue(p.initial)
        .accessibilityIdentifier("profile-badge")
        .confirmationDialog("Profile", isPresented: $picking, titleVisibility: .visible) {
            ForEach(session.profiles) { other in
                Button(label(other)) { session.switchTo(other.id) }
                    .accessibilityIdentifier("profile:\(other.key)")
            }
            Button("New profile…") { adding = true }
                .accessibilityIdentifier("new-profile")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Every profile's alarms ring, whichever one you're on.")
        }
        .newProfileAlert(isPresented: $adding)
    }

    private func label(_ p: Profile) -> String {
        var s = p.name
        if p.id == session.current { s += " (this one)" }
        let n = session.waitingCount(p.id)
        if n > 0 { s += " · \(n) waiting" }
        return s
    }
}

extension View {
    /// Every page's bar (not the alarm screen's or the scanner's): ☰ for the menu at the
    /// top left (after Back), the profile badge at the top right.
    func pageBar() -> some View {
        toolbar {
            ToolbarItem(placement: .topBarLeading) { MenuButton() }
            ToolbarItem(placement: .topBarTrailing) { ProfileBadge() }
        }
    }

    /// "New profile": asks for a name, makes it and switches to it.
    func newProfileAlert(isPresented: Binding<Bool>) -> some View {
        modifier(NewProfileAlert(isPresented: isPresented))
    }
}

private struct NewProfileAlert: ViewModifier {
    @Binding var isPresented: Bool
    @State private var name = ""

    func body(content: Content) -> some View {
        content.alert("New profile", isPresented: $isPresented) {
            TextField("e.g. Work", text: $name)
                .textInputAutocapitalization(.words)
                .accessibilityIdentifier("profile-name")
            Button("Create") {
                if let p = ProfileSession.shared.add(name) { ProfileSession.shared.switchTo(p.id) }
                name = ""
            }
            .accessibilityIdentifier("profile-create")
            Button("Cancel", role: .cancel) { name = "" }
        } message: {
            Text("A separate setup, say for work: its own check-ins and tasks, settings, Gist folder and devices. It starts empty.")
        }
    }
}

/// Other profiles with check-ins waiting (their alarms ring here too): a way over to them.
struct OtherProfilesWaiting: View {
    private var session: ProfileSession { .shared }

    var body: some View {
        ForEach(session.otherWaiting) { item in
            HStack(spacing: 12) {
                ProfileAvatar(profile: item.profile, size: 28)
                Text("\(item.profile.name): \(item.count) waiting")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 0)
                Button("Switch") { session.switchTo(item.profile.id) }
                    .accessibilityIdentifier("profile-switch:\(item.profile.key)")
            }
            .padding(12)
            .background(Color.orange.opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
            .accessibilityIdentifier("profile-waiting:\(item.profile.key)")
        }
    }
}

/// Settings' Profiles section: each profile with its picture, and switching, renaming,
/// deleting and adding.
struct ProfilesSection: View {
    private var session: ProfileSession { .shared }
    @State private var adding = false
    @State private var renaming: Profile?
    @State private var newName = ""
    @State private var deleting: Profile?
    @State private var pictureFor: Profile?
    @State private var choosingPicture = false
    @State private var picked: PhotosPickerItem?

    var body: some View {
        Section {
            ForEach(session.profiles) { p in
                HStack(spacing: 12) {
                    ProfileAvatar(profile: p, size: 40)
                    Text(p.id == session.current ? "\(p.name) (this one)" : p.name)
                        .fontWeight(p.id == session.current ? .semibold : .regular)
                        .accessibilityIdentifier("profile-row:\(p.key)")
                    Spacer(minLength: 0)
                    Menu {
                        if p.id != session.current {
                            Button("Switch to it") { session.switchTo(p.id) }
                                .accessibilityIdentifier("profile-switch:\(p.key)")
                        }
                        Button("Rename…") {
                            newName = p.name
                            renaming = p
                        }
                        .accessibilityIdentifier("profile-rename:\(p.key)")
                        Button("Choose a picture…") {
                            pictureFor = p
                            choosingPicture = true
                        }
                        .accessibilityIdentifier("picture-choose:\(p.key)")
                        if ProfilePictures.has(p.id) {
                            Button("Remove the picture") { session.removePicture(p.id) }
                                .accessibilityIdentifier("picture-remove:\(p.key)")
                        }
                        if Profiles.canRemove(AppDB.shared, p.id) {
                            Button("Delete…", role: .destructive) { deleting = p }
                                .accessibilityIdentifier("profile-delete:\(p.key)")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle").imageScale(.large)
                    }
                    .accessibilityLabel("\(p.name): more")
                    .accessibilityIdentifier("profile-menu:\(p.key)")
                }
            }
            Button("New profile…") { adding = true }
                .accessibilityIdentifier("new-profile")
        } header: {
            Text("Profiles")
        } footer: {
            Text("Separate setups, say Personal and Work. Every profile's alarms ring, whichever one you're on. Pictures stay on this phone.")
        }
        .newProfileAlert(isPresented: $adding)
        .alert("Rename profile", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("e.g. Work", text: $newName)
                .textInputAutocapitalization(.words)
                .accessibilityIdentifier("profile-name")
            Button("Rename") {
                if let p = renaming { session.rename(p.id, newName) }
                renaming = nil
            }
            .accessibilityIdentifier("profile-rename-ok")
            Button("Cancel", role: .cancel) { renaming = nil }
        }
        .confirmationDialog(deleting.map { "Delete \($0.name)?" } ?? "",
                            isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                            titleVisibility: .visible) {
            Button("Delete", role: .destructive) {
                if let p = deleting { session.remove(p.id) }
                deleting = nil
            }
            .accessibilityIdentifier("profile-delete-ok")
            Button("Cancel", role: .cancel) { deleting = nil }
        } message: {
            Text("Its check-ins, tasks, answers and settings are deleted from this phone, and its alarms stop. What it synced to its folders stays there.")
        }
        .photosPicker(isPresented: $choosingPicture, selection: $picked, matching: .images)
        .onChange(of: picked) { _, item in
            guard let item, let p = pictureFor else { return }
            picked = nil
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), session.setPicture(p.id, data) { return }
                session.model.notice = "That picture couldn't be used."
            }
        }
    }
}

import CoreImage.CIFilterBuiltins
import GistCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Connections, as on Android: a link to set up this device (until your name and its name are
/// set), + New connection, then one list of cards for your devices and the people you share
/// with (who it's with, its type, and their picture). This device has a page of its own. + New connection walks through it: who it's with, then creating it (show a code) or
/// connecting to one (scan or type it), and, creating, automatic (Gist's own Syncthing) or
/// manual (a folder you share with any app). The side connecting sees who and what it's
/// connecting to (the other side's preview: through Syncthing's setup folder, or in the manual
/// connection's folder) and confirms before anything is saved; "Not this one" withdraws the
/// code on the other side.
struct ConnectionsView: View {
    @Environment(AppModel.self) private var model
    @State private var message: String?
    @State private var startingOver: StartOver?

    // A new connection, step by step.
    @State private var askingWho = false
    @State private var choosing: Character?
    @State private var askingPerson = false
    /// How should it connect? For your devices ("d") or a person ("c", with their name).
    @State private var askingHow: (kind: Character, who: String)?
    /// Finding the device that showed an automatic code (before asking).
    @State private var finding: EasyCode?
    @State private var findTask: Task<Void, Never>?
    @State private var working: String?
    @State private var person = ""
    @State private var askingMyName = false
    @State private var myName = ""
    @State private var afterName: (() -> Void)?
    @State private var joining: Character?
    @State private var showing: ShownCode?
    @State private var confirming: Confirm?

    // A card's details, and what they lead to.
    @State private var detail: Detail?
    @State private var picking: Pick?
    @State private var confirmRemove: Connection?
    @State private var confirmRemoveDevice: (side: String, name: String)?
    @State private var confirmLeave = false
    @State private var confirmAdopt: Connection?

    enum Pick: Identifiable {
        /// A folder from another app for this profile's folder, or the folder a code joins.
        case root, join(LinkInvite), adopt(String)
        var id: String {
            switch self {
            case .root: return "root"
            case .join(let i): return "join:" + i.code
            case .adopt(let id): return "adopt:" + id
            }
        }
    }

    /// A code showing here: for your devices, or for a person (their connection's id).
    struct ShownCode: Identifiable {
        let title: String
        let how: String
        let invite: LinkInvite
        let expires: Int
        let person: String?
        /// What the QR code holds (an automatic code holds more than the invite).
        var qr: String? = nil
        /// An automatic code: its folder (to hear how it ended), and no code to type.
        var autoFolder: String? = nil
        var id: String { invite.code }
        var qrText: String { qr ?? invite.qr }
        var typable: Bool { autoFolder == nil }
    }

    /// Asking before connecting: [preview] is what the other side says it is (nil: it didn't).
    struct Confirm: Identifiable {
        let invite: LinkInvite
        let preview: ConnectPreview?
        /// The folder it joins (one you picked; nil: the one in your Gist folder).
        let picked: String?
        /// An automatic code: answered through Syncthing.
        var easy: EasyCode? = nil
        var id: String { invite.code }
    }

    enum Detail: Identifiable {
        case waiting, device(side: String, name: String, code: String), link(String)
        var id: String {
            switch self {
            case .waiting: return "waiting"
            case .device(let side, _, _): return "device:" + side
            case .link(let id): return "link:" + id
            }
        }
    }

    private var parts: SyncParts { model.sync }

    init() {}

    /// The page itself, before its dialogs.
    private var page: some View {
        Form {
            setupLink
            Section {
                Button {
                    askingWho = true
                } label: {
                    Label("New connection", systemImage: "plus").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
                .accessibilityIdentifier("new-connection")
                if let working {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text(working).foregroundStyle(Theme.muted)
                    }
                    .accessibilityIdentifier("working")
                }
            }
            #if DEBUG
            if let code = model.debugInviteCode {
                Text(code).font(.caption2).accessibilityIdentifier("debug-invite-code")
            }
            #endif
            cards
            if !parts.connections.all.isEmpty || parts.devices.folder != nil {
                Section {
                    Button("Check for changes now") { model.syncNow() }.accessibilityIdentifier("sync-now")
                }
            }
        }
        .navigationTitle("Connections")
        .pageBar()
        .onAppear {
            // Not syncing with your devices: no connections kept on them (a device that left
            // before this was tidied up has some).
            if parts.devices.folder == nil { parts.connections.keepRemoteOnlyFrom([]) }
            makeGistFolder()
            tryWaiting(quiet: true)
        }
        .refreshable { model.syncNow() }
        .task {
            // Every few seconds: a code here turned down (withdrawn) or used, and a join
            // waiting for its folder.
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(3))
                poll()
            }
        }
    }

    /// The page with the steps of a new connection.
    private var withNewConnection: some View {
        page
        .confirmationDialog("New connection", isPresented: $askingWho, titleVisibility: .visible) {
            Button("It's my device") { choosing = "d" }.accessibilityIdentifier("new-device")
            Button("Another person") { choosing = "c" }.accessibilityIdentifier("new-person")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Who's the connection with? Your device: another of your phones or tablets, everything kept in step. Another person: share check-ins and tasks with someone.")
        }
        .confirmationDialog(choosing == "d" ? "It's my device" : "Another person",
                            isPresented: Binding(get: { choosing != nil }, set: { if !$0 { choosing = nil } }),
                            titleVisibility: .visible, presenting: choosing) { kind in
            Button("Create the connection") { create(kind) }.accessibilityIdentifier("new-create")
            Button(kind == "d" ? "Connect to my other device's" : "Connect to someone else's") { connect(kind) }
                .accessibilityIdentifier("new-connect")
            Button("Cancel", role: .cancel) {}
        } message: { kind in
            Text("Are you creating the connection (show a code for \(kind == "d" ? "your other device" : "their phone") to scan), or connecting to one (scan the code \(kind == "d" ? "your other device" : "their phone") shows)?")
        }
        .alert("Who's it with?", isPresented: $askingPerson) {
            TextField("e.g. Jess", text: $person).accessibilityIdentifier("invite-who")
            Button("Next") {
                let who = person.trimmingCharacters(in: .whitespaces)
                guard !who.isEmpty else { return }
                if canAuto { later { askingHow = ("c", who) } } else { startPerson(who) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Their name: Gist makes a folder for the connection, named for them.")
        }
        .confirmationDialog("How should it connect?",
                            isPresented: Binding(get: { askingHow != nil }, set: { if !$0 { askingHow = nil } }),
                            titleVisibility: .visible, presenting: askingHow) { how in
            Button("Automatic connection") { later { createAuto(how.kind, how.who) } }.accessibilityIdentifier("new-auto")
            Button("Manual connection") { later { how.kind == "d" ? startDevices() : startPerson(how.who) } }
                .accessibilityIdentifier("new-manual")
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Automatic: Gist keeps the two in step itself, over the internet, encrypted. Manual: through a folder you share with an app of your choice.")
        }
        .sheet(item: $finding) { code in
            NavigationStack {
                VStack(spacing: 16) {
                    ProgressView()
                    Text("Keep Gist open on both. This takes a few seconds, or longer when they're not on the same Wi-Fi.")
                        .multilineTextAlignment(.center).foregroundStyle(Theme.muted)
                }
                .padding()
                .navigationTitle("Finding the other device…")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { cancelFinding(code) }.accessibilityIdentifier("finding-cancel")
                    }
                }
            }
            .presentationDetents([.medium])
            .interactiveDismissDisabled()
        }
        .alert("Your name", isPresented: $askingMyName) {
            TextField("e.g. Alex", text: $myName).accessibilityIdentifier("ask-my-name")
            Button("Next") {
                let n = myName.trimmingCharacters(in: .whitespaces)
                guard !n.isEmpty else { return }
                model.linkName = n
                afterName?()
                afterName = nil
            }
            Button("Cancel", role: .cancel) { afterName = nil }
        } message: {
            Text("What the people you connect with see.")
        }
    }

    var body: some View {
        let _ = model.syncRevision
        withNewConnection
        .sheet(item: $showing) { shown in
            InviteSheet(shown: shown) { cancelCode(shown) }
        }
        .sheet(isPresented: Binding(get: { joining != nil }, set: { if !$0 { joining = nil } })) {
            JoinSheet(kind: joining ?? "c") { code in
                joining = nil
                Task {
                    try? await Task.sleep(for: .milliseconds(500)) // after the sheet's gone
                    scanned(code)
                }
            }
        }
        .sheet(item: $confirming) { c in
            ConfirmConnectSheet(invite: c.invite, preview: c.preview, auto: c.easy != nil,
                                onYes: { answered(c, yes: true) }, onNo: { answered(c, yes: false) })
                .interactiveDismissDisabled()
        }
        .sheet(item: $detail) { d in
            NavigationStack { detailView(d) }
                .presentationDetents([.medium, .large])
        }
        .sheet(item: $picking) { p in
            FolderPicker { url in
                picking = nil
                guard let url else { return }
                picked(p, url)
            }
        }
        .alert("Connections", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(message ?? "")
        }
        .alert("Start My devices over?", isPresented: Binding(get: { startingOver != nil }, set: { if !$0 { startingOver = nil } }),
               presenting: startingOver) { o in
            Button("Start over", role: .destructive) {
                do {
                    try model.startDevicesOver(o.folder)
                    later { o.then() }
                } catch {
                    later { message = "Couldn't start My devices over: \(error.localizedDescription)" }
                }
            }
            .accessibilityIdentifier("devices-start-over")
            Button("Cancel", role: .cancel) {}
        } message: { o in
            Text(o.text)
        }
        .confirmationDialog("Remove this connection?", isPresented: Binding(get: { confirmRemove != nil },
                                                                            set: { if !$0 { confirmRemove = nil } }),
                            titleVisibility: .visible) {
            Button("Remove", role: .destructive) { if let l = confirmRemove { model.removeConnection(l.id) } }
        } message: {
            Text("You stop sharing with \(confirmRemove.map { $0.peerName.isEmpty ? "them" : $0.peerName } ?? "them") and no longer see what they share. The folder is left as it is.")
        }
        .confirmationDialog("Remove \(confirmRemoveDevice?.name ?? "it")?",
                            isPresented: Binding(get: { confirmRemoveDevice != nil }, set: { if !$0 { confirmRemoveDevice = nil } }),
                            titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                if let d = confirmRemoveDevice {
                    try? parts.devices.remove(d.side)
                    model.syncNow()
                }
            }
        } message: {
            Text("It stops getting your changes, and your devices switch to a new key it doesn't have, so it can't read anything synced from now on. Use this for a device that's lost or that you can't open; on one you have, tap Stop syncing there instead. What's already on it stays on it.")
        }
        .confirmationDialog("Stop syncing here?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Stop", role: .destructive) { model.leaveDevices() }
        } message: {
            Text("Everything stays on this device; it stops keeping in step with your others, and they stop listing it.")
        }
        .confirmationDialog("Keep it on this device?", isPresented: Binding(get: { confirmAdopt != nil },
                                                                             set: { if !$0 { confirmAdopt = nil } }),
                            titleVisibility: .visible) {
            Button("Go ahead") { if let l = confirmAdopt { adopt(l) } }
        } message: {
            Text("This device takes over reading and sharing for \(confirmAdopt.map { $0.peerName.isEmpty ? "this connection" : $0.peerName } ?? "it"), and \(confirmAdopt.map { $0.homeName.isEmpty ? "your other device" : $0.homeName } ?? "the other device") stops once it hears. Do this when that device is gone or won't be opening Gist: if both share at once before hearing, changes can clash.")
        }
    }

    // MARK: The cards

    @ViewBuilder private var cards: some View {
        let list = cardList
        Section {
            if list.isEmpty {
                Text("No connections yet.").foregroundStyle(Theme.muted).accessibilityIdentifier("no-connections")
            }
            ForEach(list) { c in
                Button { c.open() } label: {
                    HStack(spacing: 12) {
                        Group {
                            if let who = c.person {
                                PersonAvatar(id: who.id, name: who.name, picture: who.picture, size: 36)
                            } else {
                                Text(c.icon).font(.title2).frame(minWidth: 36)
                            }
                        }
                        .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(c.title).font(.headline).lineLimit(2)
                            Text(c.type).font(.subheadline).foregroundStyle(Theme.muted)
                            if let extra = c.extra { Text(extra).font(.footnote).foregroundStyle(Theme.muted) }
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.right").font(.footnote).foregroundStyle(Theme.muted)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier(c.id)
            }
        }
    }

    struct Card: Identifiable {
        let id: String
        let icon: String
        let title: String
        let type: String
        var extra: String? = nil
        /// A connected person: their picture (or first letter) instead of the icon.
        var person: (id: String, name: String, picture: UIImage?)? = nil
        let open: () -> Void
    }

    /// Every connection, devices and people alike.
    private var cardList: [Card] {
        var out: [Card] = []
        if let w = parts.gistFolder.waiting {
            out.append(Card(id: "join-waiting", icon: w.hasPrefix("d:") ? "📱" : "👤", title: "Connecting…",
                            type: "\(w.hasPrefix("d:") ? "Your device" : "Person") · waiting for its folder to arrive") { detail = .waiting })
        }
        let d = parts.devices
        if d.folder != nil && !d.ready {
            out.append(Card(id: "devices-waiting", icon: "📱", title: "Your devices",
                            type: "Waiting to be let in: open Gist on the device whose code you used") {})
        }
        for o in d.others() {
            out.append(Card(id: "device:\(o.side)", icon: "📱", title: o.name, type: "Your device · \(devicesHow)",
                            extra: d.status(o.side).text(TimeText.done)) {
                detail = .device(side: o.side, name: o.name, code: o.code)
            })
        }
        for l in parts.connections.all {
            let type = "Person · \(how(EasyIds.linkFolderId(l.id)))"
            if l.connected {
                let mine = model.checkins.filter { $0.sharedWith.contains(l.id) }.count
                let theirs = parts.connections.shared(l).count
                let who = l.peerName.isEmpty ? "Someone" : l.peerName
                out.append(Card(id: "link:\(l.id)", icon: "👤", title: who, type: type,
                                extra: "You share \(Self.plural(mine, "item")) · they share \(Self.plural(theirs, "item"))",
                                person: (l.id, who, ProfilePictures.peer(l.id, parts.connections.pictureData(l)))) {
                    detail = .link(l.id)
                })
            } else if l.isHere {
                out.append(Card(id: "link:\(l.id)", icon: "👤", title: "Waiting for \(Self.personOf(l) ?? "them") to join",
                                type: "\(type) · code open") { detail = .link(l.id) })
            } else {
                out.append(Card(id: "link:\(l.id)", icon: "👤", title: "Waiting for someone to join",
                                type: "\(type) · code on \(l.homeName.isEmpty ? "your other device" : l.homeName)") { detail = .link(l.id) })
            }
        }
        return out
    }

    static func plural(_ n: Int, _ word: String) -> String { n == 1 ? "1 \(word)" : "\(n) \(word)s" }

    /// People/<name>: who a connection's folder is for.
    static func personOf(_ l: Connection) -> String? {
        guard let r = l.folder.range(of: "\(GistFolder.peopleName)/", options: .backwards) else { return nil }
        let n = String(l.folder[r.upperBound...])
        return n.isEmpty || n.contains("/") ? nil : n
    }

    // MARK: Setting up

    /// Until you've set your name (people see it) and this device's name (your devices list
    /// it): a link to set the one still missing, first on the page.
    @ViewBuilder private var setupLink: some View {
        let noName = model.linkName.trimmingCharacters(in: .whitespaces).isEmpty
        if noName || !parts.devices.named {
            Section {
                NavigationLink(value: noName ? Route.profile : Route.thisDevice) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(noName ? "Set your name" : "Name this device").font(.headline)
                            .accessibilityIdentifier("setup-link-text")
                        Text(noName ? "People you connect with see it." : "Your other devices list it by this name.")
                            .font(.footnote).foregroundStyle(Theme.muted)
                    }
                }
                .accessibilityIdentifier("setup-link")
            }
        }
    }


    /// The profile's folder, with People in it, so it's there in Files from the start.
    private func makeGistFolder() {
        guard let root = parts.gistFolder.root, root.hasPrefix("docs:"), let u = try? FolderAccess.url(root) else { return }
        try? FileManager.default.createDirectory(at: u.appendingPathComponent(GistFolder.peopleName, isDirectory: true),
                                                 withIntermediateDirectories: true)
    }

    // MARK: Details

    @ViewBuilder private func detailView(_ d: Detail) -> some View {
        switch d {
        case .waiting:
            Form {
                Text("Waiting for the connection's folder to arrive in your Gist folder (\(parts.gistFolder.waiting?.hasPrefix("d:") == true ? "as My devices" : "in People")). Gist asks you as soon as it's there.")
                Button("Look again") { detail = nil; tryWaiting(quiet: false) }.accessibilityIdentifier("join-look")
                Button("It's in another folder: pick it…") {
                    guard let w = parts.gistFolder.waiting, let inv = LinkInvite.parse(String(w.dropFirst(2))) else { return }
                    detail = nil
                    Task {
                        try? await Task.sleep(for: .milliseconds(500))
                        picking = .join(inv)
                    }
                }
                .accessibilityIdentifier("join-pick")
                Button("Cancel it", role: .destructive) {
                    parts.gistFolder.waiting = nil
                    detail = nil
                    model.syncNow()
                }
                .accessibilityIdentifier("join-cancel")
            }
            .navigationTitle("Connecting…")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { detail = nil } } }
        case .device(let side, let name, let code):
            Form {
                Text("Your device · \(devicesHow)").accessibilityIdentifier("device-type")
                let status = parts.devices.status(side)
                Text(status.text(TimeText.done)).foregroundStyle(Theme.muted).accessibilityIdentifier("device-status:\(side)")
                if status.behind > 0 {
                    Text("It catches up the next time it syncs with your devices.").font(.footnote).foregroundStyle(Theme.muted)
                }
                Text("Code \(code): the same on both devices when nobody swapped a key.").foregroundStyle(Theme.muted)
                Text("Its files: from-\(side) in My devices.").font(.footnote).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("device-folder:\(side)")
                if parts.devices.ready {
                    Button("Remove", role: .destructive) {
                        detail = nil
                        confirmRemoveDevice = (side, name)
                    }
                }
            }
            .navigationTitle(name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { detail = nil } } }
        case .link(let id):
            if let l = parts.connections.get(id) ?? parts.connections.all.first(where: { $0.id == id }) {
                linkDetail(l)
            } else {
                Text("This connection is gone.").toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { detail = nil } } }
            }
        }
    }

    @ViewBuilder private func linkDetail(_ l: Connection) -> some View {
        Form {
            Text("Person · \(how(EasyIds.linkFolderId(l.id)))").accessibilityIdentifier("link-type:\(l.id)")
            if l.connected {
                Text("Code \(l.code ?? ""): it's the same on their phone when nobody swapped a key. Compare it once.")
                    .foregroundStyle(Theme.muted).accessibilityIdentifier("link-code:\(l.id)")
                Text("In its folder: yours is from-\(l.side), theirs from-\(l.peer ?? "").")
                    .font(.footnote).foregroundStyle(Theme.muted)
                Toggle("Show on the start page", isOn: Binding(get: { l.shown }, set: { on in
                    parts.connections.setShown(l.id, on)
                    model.syncNow()
                }))
                .accessibilityIdentifier("link-shown:\(l.id)")
            } else if l.isHere {
                Text("They scan the code on their phone to connect.").foregroundStyle(Theme.muted)
                Button("Show the code") {
                    detail = nil
                    Task {
                        try? await Task.sleep(for: .milliseconds(500))
                        showLinkCode(l)
                    }
                }
                .accessibilityIdentifier("link-invite:\(l.id)")
                Button("Cancel the code", role: .destructive) {
                    detail = nil
                    cancelPersonCode(l)
                    message = "Cancelled: the code no longer works."
                }
                .accessibilityIdentifier("link-cancel:\(l.id)")
            } else {
                Text("The code is on \(l.homeName.isEmpty ? "your other device" : l.homeName).").foregroundStyle(Theme.muted)
            }
            if !l.isHere {
                Text("Kept on \(l.homeName.isEmpty ? "your other device" : l.homeName): it reads and shares for this connection, and what you change here reaches it through your devices.")
                    .font(.footnote).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("link-home:\(l.id)")
                Button("Keep it on this device instead…") { detail = nil; confirmAdopt = l }
                    .accessibilityIdentifier("link-adopt:\(l.id)")
            } else if l.connected {
                if parts.devices.folder != nil {
                    Text("Kept on this device: it reads and shares for this connection for all your devices.")
                        .font(.footnote).foregroundStyle(Theme.muted)
                }
                Button("Remove", role: .destructive) { detail = nil; confirmRemove = l }
                    .accessibilityIdentifier("link-remove:\(l.id)")
            }
        }
        .navigationTitle(l.connected ? (l.peerName.isEmpty ? "Someone" : l.peerName)
                         : l.isHere ? "Waiting for \(Self.personOf(l) ?? "them")" : "Waiting for someone to join")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { detail = nil } } }
    }

    // MARK: A new connection

    /// You've a name to show them; asks for it if not, then [then].
    private func withName(_ then: @escaping () -> Void) {
        if !model.linkName.trimmingCharacters(in: .whitespaces).isEmpty { return then() }
        myName = ""
        afterName = then
        later { askingMyName = true }
    }

    /// After a dialog has gone (SwiftUI shows one at a time).
    private func later(_ f: @escaping () -> Void) {
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            f()
        }
    }

    /// Creating: a person (who for), then the code. (Automatic connections come later on the iPhone.)
    private func create(_ kind: Character) {
        let d = parts.devices
        if kind == "d" {
            if d.folder != nil && !d.ready {
                return later { message = "This device is still waiting to be let in by your other device." }
            }
            return later { if canAuto { askingHow = ("d", "") } else { startDevices() } }
        }
        withName {
            person = ""
            later { askingPerson = true }
        }
    }

    /// Connecting: scan the code the other side shows, or type it.
    private func connect(_ kind: Character) {
        if kind == "d" && parts.devices.folder != nil {
            return later { message = "This device already syncs with your devices." }
        }
        if kind == "c" { withName { later { joining = kind } } } else { later { joining = kind } }
    }

    /// Makes My devices in the Gist folder (this device the first in it); true when it's ready
    /// now. If it's there from before (this device stopped syncing in it): leftovers nobody uses
    /// are cleared; devices still in it are named, with Start over (then [then]) or connecting.
    private func setUpDevices(_ then: @escaping () -> Void) -> Bool {
        guard let loc = parts.gistFolder.devices() else { return false }
        do {
            if let f = try? FolderAccess.folder(loc), Devices.groupOf(f) != nil {
                let others = Devices.othersIn(f)
                if !others.isEmpty {
                    startingOver = StartOver(folder: loc, others: others, then: then)
                    return false
                }
                try model.startDevicesOver(loc) // only leftovers: nobody else is in it
            } else {
                try model.setUpDevices(loc)
            }
            return true
        } catch {
            message = "Couldn't make My devices in your Gist folder: \(error.localizedDescription)"
            return false
        }
    }

    /// Devices still in a My devices this device isn't in: start over, or cancel and connect.
    struct StartOver {
        let folder: String
        let others: [String]
        let then: () -> Void

        var names: String {
            switch others.count {
            case 1: return others[0]
            case 2: return "\(others[0]) and \(others[1])"
            default: return others.dropLast().joined(separator: ", ") + " and " + others.last!
            }
        }

        var text: String {
            let one = others.count == 1
            return "\(names) still \(one ? "syncs" : "sync") in My devices. To join \(one ? "it" : "them") again, cancel and scan a code from \(one ? "it" : "one").\n\nStart over empties My devices, here and on \(one ? "it" : "them"): \(one ? "it stops" : "they stop") syncing (keeping everything) and can connect again."
        }
    }

    /// Your devices: sets up My devices if it isn't, puts this side's preview there, and shows the code.
    private func startDevices() {
        let d = parts.devices
        if d.folder == nil && !setUpDevices({ startDevices() }) { return }
        guard let i = d.invitation() else { return }
        if let loc = d.folder, let f = try? FolderAccess.folder(loc) {
            try? Handshake.putPreview(f, token: i.invite.token, model.connectPreview("d"))
        }
        showing = ShownCode(title: "Your device",
                            how: "Share My devices (in your Gist folder) with your other device, using a sync app. On it, in Gist: Connections → New connection → It's my device → Connect, and scan this.",
                            invite: i.invite, expires: i.expires, person: nil)
    }

    /// A person: makes People/<who> and its connection, then shows its code.
    private func startPerson(_ who: String) {
        guard !who.isEmpty else { return }
        makeGistFolder()
        guard let loc = parts.gistFolder.newPerson(who) else { return }
        do {
            let l = try parts.connections.invite(folder: loc)
            model.syncNow()
            later { showLinkCode(l) }
        } catch {
            message = "Couldn't make the folder: check Gist can still reach its folder."
        }
    }

    /// A person's code (again), with this side's preview in their folder.
    private func showLinkCode(_ l: Connection) {
        guard let i = parts.connections.invitation(l) else { return }
        if let f = try? FolderAccess.folder(l.folder) {
            try? Handshake.putPreview(f, token: i.invite.token, model.connectPreview("c"))
        }
        let folder = Self.personOf(l)
        showing = ShownCode(title: "Connect with \(folder ?? "them")",
                            how: (folder.map { "Share People/\($0) (in your Gist folder) with them, using a sync app. " } ?? "") +
                                "On their phone, in Gist: Connections → New connection → Another person → Connect, and scan this (or type the code).",
                            invite: i.invite, expires: i.expires, person: l.id)
    }

    /// "Cancel the code": withdrawn at once.
    private func cancelCode(_ shown: ShownCode) {
        showing = nil
        if let id = shown.person {
            if let l = parts.connections.get(id) { cancelPersonCode(l) }
        } else if let folder = shown.autoFolder {
            parts.devices.cancelInvitation()
            let easy = parts.easy
            Task { await easy.cancelOffer(AutoConnections.shared.api, folder) }
        } else {
            parts.devices.cancelInvitation()
            if let loc = parts.devices.folder, let f = try? FolderAccess.folder(loc) { Handshake.clear(f) }
            model.syncNow()
        }
    }

    /// A code scanned or typed: before anything is saved, Gist waits for its folder and asks.
    private func scanned(_ text: String) {
        let raw = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let easy = EasyCode.parse(raw)
        guard let inv = easy?.invite ?? LinkInvite.parse(raw) else { message = "That isn't a Gist connection code."; return }
        if easy != nil && !auto.available { message = "This copy of Gist can't make automatic connections."; return }
        if inv.kind == "d" && parts.devices.folder != nil { message = "This device already syncs with your devices."; return }
        if let easy {
            if inv.kind == "c" { withName { reachThenConfirm(easy) } } else { reachThenConfirm(easy) }
            return
        }
        let go = {
            parts.gistFolder.waiting = "\(inv.kind):\(inv.code)"
            makeGistFolder()
            tryWaiting(quiet: false)
        }
        if inv.kind == "c" { withName(go) } else { go() }
    }

    /// The folder a manual code joins, once it's here: My devices (set up), or theirs in People.
    private func arrivedFolder(_ inv: LinkInvite) -> String? {
        let gf = parts.gistFolder
        if inv.kind == "d" {
            guard let loc = gf.devices(), let f = try? FolderAccess.folder(loc), Devices.groupOf(f) != nil else { return nil }
            return loc
        }
        return parts.connections.findInvited(Array(gf.people().values), inv)
    }

    /// Joins with the code waiting for its folder, if the folder's here: asks first.
    private func tryWaiting(quiet: Bool) {
        let gf = parts.gistFolder
        guard let w = gf.waiting else { return }
        guard let inv = LinkInvite.parse(String(w.dropFirst(2))) else { gf.waiting = nil; return }
        if !gf.waitingConfirmed {
            guard confirming == nil else { return }
            guard let loc = arrivedFolder(inv), let f = try? FolderAccess.folder(loc) else {
                if !quiet { message = "Its folder isn't here yet: Gist asks you as soon as it arrives." }
                model.syncNow()
                return
            }
            confirming = Confirm(invite: inv, preview: Handshake.preview(f, token: inv.token), picked: nil)
            return
        }
        if join(inv, at: nil, quiet: quiet) { gf.waiting = nil }
        model.syncNow()
    }

    /// The answer to "Connect?".
    private func answered(_ c: Confirm, yes: Bool) {
        confirming = nil
        if let easy = c.easy { return answerEasy(easy, yes: yes) }
        let gf = parts.gistFolder
        if yes {
            if let loc = c.picked {
                if join(c.invite, at: loc, quiet: false) { gf.waiting = nil }
            } else {
                gf.waitingConfirmed = true
                tryWaiting(quiet: false)
            }
            return
        }
        let loc = c.picked ?? arrivedFolder(c.invite)
        if let loc, let f = try? FolderAccess.folder(loc) { try? Handshake.decline(f, token: c.invite.token) }
        gf.waiting = nil
        model.syncNow()
        later { message = "Nothing was saved. Their code stops working as soon as their Gist sees your answer in the folder." }
    }

    /// Joins with [inv] in [loc] (nil: the folder in your Gist folder). False when it's not there yet.
    private func join(_ inv: LinkInvite, at picked: String?, quiet: Bool) -> Bool {
        let gf = parts.gistFolder
        if inv.kind == "d" {
            guard let loc = picked ?? gf.devices() else { return false }
            if parts.devices.folder != nil { later { message = "This device already syncs with your devices." }; return true }
            do {
                try model.joinDevices(loc, inv)
                later { message = "Joined. Open Gist on the device that showed the code to let this one in." }
                return true
            } catch {
                if !quiet { later { message = "My devices isn't here yet, or the code's device isn't in it yet." } }
                return false
            }
        }
        guard let loc = picked ?? parts.connections.findInvited(Array(gf.people().values), inv) else {
            if !quiet { later { message = "Their folder isn't in People yet." } }
            return false
        }
        do {
            let l = try model.joinConnection(loc, inv)
            later { message = "Connected with \(l.peerName.isEmpty ? "them" : l.peerName)." }
            return true
        } catch {
            if !quiet { later { message = Self.problem(error) } }
            return false
        }
    }

    // MARK: Automatic connections

    private var auto: AutoConnections { .shared }

    /// Automatic connections are offered: this build has Syncthing, and the folders are in the
    /// Gist folder in Gist's own storage (Syncthing reaches them by path).
    private var canAuto: Bool { auto.available && parts.gistFolder.picked == nil }

    /// "Automatic" (set up by automatic connections) or "Manual" (a folder you share yourself).
    private func how(_ folderId: String) -> String { parts.easy.isAuto(folderId) ? "Automatic" : "Manual" }

    private var devicesHow: String { parts.devices.groupId.map { how(EasyIds.folderId($0)) } ?? "Manual" }

    /// Withdraws a person's code: the connection waiting for them goes, and nobody can join with it.
    private func cancelPersonCode(_ l: Connection) {
        let folder = EasyIds.linkFolderId(l.id)
        let easy = parts.easy
        let wasAuto = easy.isAuto(folder)
        model.cancelPerson(l)
        Task {
            await easy.cancelOffer(auto.api, folder)
            if wasAuto { await easy.unshare(auto.api, folder) }
        }
    }

    /// Creating, automatically: your devices (setting up My devices first if it isn't), or a person.
    private func createAuto(_ kind: Character, _ who: String) {
        let d = parts.devices
        if kind == "d" && d.folder == nil && !setUpDevices({ createAuto(kind, who) }) { return }
        working = "Starting…"
        Task {
            defer { working = nil }
            do {
                let api = try await auto.ensureRunning()
                if kind == "d" {
                    guard let i = d.invitation(), let group = d.groupId, let loc = d.folder,
                          let path = FolderAccess.path(loc) else { throw SyncthingAPI.Failure(description: "Set up your devices first.", status: 0) }
                    let code = try await parts.easy.offerDevices(api, invite: i.invite, until: i.expires, group: group, path: path,
                                                                 location: loc, label: EasyConnect.devicesLabel(profileName),
                                                                 preview: model.connectPreview("d"))
                    await auto.setOn(true)
                    showing = ShownCode(title: "Your device",
                                        how: "On your other device, in Gist: Connections → New connection → It's my device → Connect, and scan this. Keep Gist open on both until it's in.",
                                        invite: i.invite, expires: i.expires, person: nil, qr: code.qr, autoFolder: code.folderId)
                } else {
                    makeGistFolder()
                    guard let loc = parts.gistFolder.newPerson(who), let path = FolderAccess.path(loc) else {
                        throw SyncthingAPI.Failure(description: "No Gist folder.", status: 0)
                    }
                    let l = try parts.connections.invite(folder: loc)
                    guard let i = parts.connections.invitation(l) else { throw SyncthingAPI.Failure(description: "No code.", status: 0) }
                    let name = String(loc.split(separator: "/").last ?? "")
                    let code = try await parts.easy.offerPerson(api, invite: i.invite, until: i.expires, linkId: l.id, path: path,
                                                                location: loc, label: "Gist · \(name)", preview: model.connectPreview("c"),
                                                                myName: model.linkName)
                    await auto.setOn(true)
                    model.syncNow()
                    showing = ShownCode(title: "Connect with \(who)",
                                        how: "On their phone, in Gist: Connections → New connection → Another person → Connect, and scan this. Keep Gist open on both until you see each other.",
                                        invite: i.invite, expires: i.expires, person: l.id, qr: code.qr, autoFolder: code.folderId)
                }
            } catch {
                message = "Couldn't start the automatic connection: \(error)"
            }
        }
    }

    private var profileName: String { ProfileSession.shared.currentProfile.name }

    /// Automatic: reaches the device that showed [code] (through a setup folder only), waits for
    /// what it says it is, and asks. Cancelled or never reached, everything's dropped.
    private func reachThenConfirm(_ code: EasyCode) {
        let easy = parts.easy
        later { finding = code }
        findTask?.cancel()
        findTask = Task {
            do {
                let api = try await auto.ensureRunning()
                try await easy.reach(api, code)
                let until = Date().addingTimeInterval(120)
                var found: ConnectPreview?
                while found == nil, !Task.isCancelled, Date() < until {
                    found = easy.preview(code)
                    if found == nil { try? await Task.sleep(for: .seconds(1)) }
                }
                guard !Task.isCancelled else { return }
                finding = nil
                if let found {
                    later { confirming = Confirm(invite: code.invite, preview: found, picked: nil, easy: code) }
                } else {
                    await easy.abandon(api, code)
                    later { message = "Couldn't reach the other device. Check both are online with Gist open on the Connections page, then scan again." }
                }
            } catch {
                finding = nil
                later { message = "Couldn't start the automatic connection: \(error)" }
            }
        }
    }

    private func cancelFinding(_ code: EasyCode) {
        findTask?.cancel()
        finding = nil
        let easy = parts.easy
        Task { await easy.abandon(auto.api, code) }
        later { message = "Cancelled: nothing was saved." }
    }

    /// Automatic: tells the other device yes (then joins) or no (it withdraws its code).
    private func answerEasy(_ code: EasyCode, yes: Bool) {
        let easy = parts.easy
        let gf = parts.gistFolder
        working = yes ? "Connecting…" : "Telling the other device…"
        Task {
            defer { working = nil }
            do {
                let api = try await auto.ensureRunning()
                let heard = try await easy.answer(api, code, yes: yes) {
                    // Where the folder goes (My devices, or People/<their name>), and the join waiting for it.
                    let loc: String?, label: String
                    if code.invite.kind == "d" {
                        loc = gf.devices()
                        label = EasyConnect.devicesLabel(profileName)
                    } else {
                        makeGistFolder()
                        loc = gf.newPerson(code.name ?? "Someone")
                        label = "Gist · \(loc.map { String($0.split(separator: "/").last ?? "") } ?? "")"
                    }
                    guard let loc, let path = FolderAccess.path(loc) else { throw SyncthingAPI.Failure(description: "No Gist folder.", status: 0) }
                    gf.waiting = "\(code.invite.kind):\(code.invite.code)"
                    gf.waitingConfirmed = true // seen and said yes to first
                    try await easy.join(api, code, path: path, location: loc, label: label)
                    await auto.setOn(true)
                }
                model.syncNow()
                later {
                    if yes {
                        message = code.invite.kind == "d" ? "Connecting: this device joins your devices as soon as My devices arrives."
                            : "Connecting with \(code.name ?? "them"): you're connected as soon as their folder arrives."
                    } else {
                        message = heard ? "Done: the other device withdrew its code. Nothing was saved."
                            : "Nothing was saved. The other device didn't hear in time: its code stops working in 15 minutes."
                    }
                }
            } catch {
                later { message = "Couldn't finish the automatic connection: \(error)" }
            }
        }
    }

    /// Every few seconds while the page is open.
    private func poll() {
        let declined = model.withdrawDeclined()
        if let s = showing {
            if let folder = s.autoFolder, let answer = parts.easy.takeResult(folder) {
                showing = nil
                later {
                    message = answer == "yes" ? "They said yes: connecting."
                        : "They said it wasn't the one they meant, so the code is cancelled."
                }
            } else if !declined.isEmpty {
                showing = nil
                later { message = "They said it wasn't the one they meant, so the code is cancelled." }
            } else if let id = s.person, let l = parts.connections.get(id), l.connected {
                showing = nil
                later { message = "Connected with \(l.peerName.isEmpty ? "them" : l.peerName)." }
            } else {
                model.syncNow() // to hear who joined
            }
        }
        if parts.gistFolder.waiting != nil { tryWaiting(quiet: true) }
    }

    private func picked(_ p: Pick, _ url: URL) {
        guard let loc = try? FolderAccess.remember(url) else {
            message = "Gist couldn't keep that folder. Try another."
            return
        }
        switch p {
        case .root:
            parts.gistFolder.picked = loc
            model.syncNow()
        case .join(let inv):
            guard let f = try? FolderAccess.folder(loc) else { return }
            let fits = inv.kind == "d" ? Devices.groupOf(f) != nil : parts.connections.findInvited([loc], inv) != nil
            guard fits else {
                message = inv.kind == "d" ? "That folder isn't set up for your devices." : "That folder isn't the one for this code."
                return
            }
            later { confirming = Confirm(invite: inv, preview: Handshake.preview(f, token: inv.token), picked: loc) }
        case .adopt(let id):
            do {
                try parts.connections.adopt(id, folder: loc)
                model.syncNow()
                message = "Kept on this device now."
            } catch {
                message = Self.problem(error)
            }
        }
    }

    static func problem(_ e: Error) -> String {
        if let p = e as? Connections.JoinProblem {
            switch p {
            case .notAConnection: return "There's no code to join in that folder."
            case .alreadyYours: return "You're already in that connection."
            case .notTheirInvite: return "That code isn't for the connection in that folder."
            }
        }
        if let p = e as? Devices.JoinProblem {
            switch p {
            case .notDevices: return "That folder isn't set up for your devices."
            case .notTheirInvite: return "That code isn't from a device in that folder."
            }
        }
        if let p = e as? Connections.AdoptProblem, p == .notItsFolder {
            return "That isn't this connection's folder: pick the one you share with the other person."
        }
        return "Gist couldn't use that folder: \(e.localizedDescription)"
    }

    private func adopt(_ l: Connection) {
        let found = parts.gistFolder.people().values.first { loc in
            (try? FolderAccess.folder(loc)).flatMap { LinkProtocol.linkId($0) } == l.id
        }
        if let found, (try? parts.connections.adopt(l.id, folder: found)) != nil {
            message = "Kept on this device now."
            model.syncNow()
        } else {
            later { picking = .adopt(l.id) }
        }
    }
}

/// "Connect?": who and what the other side says it is, how it connects, and what you can
/// change, before anything is saved. As on Android.
struct ConfirmConnectSheet: View {
    let invite: LinkInvite
    let preview: ConnectPreview?
    let auto: Bool
    let onYes: () -> Void
    let onNo: () -> Void

    var body: some View {
        let device = invite.kind == "d"
        let who = preview?.name
        let them = who ?? "them"
        NavigationStack {
            Form {
                Section {
                    Text(device ? "Your device" : "Another person").font(.footnote).foregroundStyle(Theme.muted)
                    Text(device ? (preview?.device ?? "Your other device") : (who ?? "Someone"))
                        .font(.title3.bold()).accessibilityIdentifier("confirm-who")
                    if !device, let d = preview?.device {
                        Text("On \(d)").foregroundStyle(Theme.muted).accessibilityIdentifier("confirm-device")
                    }
                    if device, let who { Text("\(who)'s").foregroundStyle(Theme.muted) }
                }
                Section {
                    Text(auto ? "Automatic connection" : "Manual connection").bold().accessibilityIdentifier("confirm-how")
                    Text(auto ? "Gist keeps you in step itself, over the internet, encrypted."
                              : "Through a folder in your Gist folder, shared with an app of your choice.")
                        .foregroundStyle(Theme.muted)
                }
                Section("What you can change") {
                    Text(device ? "Everything, from either device: check-ins, tasks, answers and settings are kept in step both ways."
                                : "Read-only both ways: you see what \(them) shares, and only \(them) can change it; \(them) sees only what you share, and only you can change that.")
                        .accessibilityIdentifier("confirm-control")
                }
                Section {
                    if device {
                        if let preview {
                            if preview.sample.isEmpty {
                                Text("There are no check-ins or tasks there yet.").accessibilityIdentifier("confirm-sample")
                            } else {
                                Text("Some of its check-ins and tasks (\(preview.count) in all)").bold()
                                Text(preview.sample.map { "• \($0)" }.joined(separator: "\n")).accessibilityIdentifier("confirm-sample")
                            }
                        } else {
                            Text("The other device didn't say what's on it.").accessibilityIdentifier("confirm-sample")
                        }
                    } else {
                        Text("Nothing is shared yet: each of you chooses what to share, check-in by check-in.")
                            .foregroundStyle(Theme.muted).accessibilityIdentifier("confirm-sample")
                    }
                }
                Section {
                    Button { onYes() } label: { Text("Connect").bold().frame(maxWidth: .infinity) }
                        .accessibilityIdentifier("confirm-yes")
                    Button(role: .destructive) { onNo() } label: { Text("Not this one").frame(maxWidth: .infinity) }
                        .accessibilityIdentifier("confirm-no")
                }
            }
            .navigationTitle(device ? "Connect to your device?" : "Connect with \(who ?? "them")?")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}

/// A code for the other side to scan: its QR code, and the code to type under it, until it
/// runs out. Cancel the code withdraws it at once.
struct InviteSheet: View {
    let shown: ConnectionsView.ShownCode
    let onCancel: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    Text(shown.how).foregroundStyle(Theme.muted)
                    if let image = Self.qr(shown.qrText) {
                        Image(uiImage: image)
                            .interpolation(.none)
                            .resizable()
                            .scaledToFit()
                            .frame(maxWidth: 260)
                            .accessibilityLabel("Connection QR code")
                            .accessibilityIdentifier("invite-qr")
                    }
                    if shown.typable {
                        Text(shown.invite.code)
                            .font(.system(.title3, design: .monospaced).bold())
                            .textSelection(.enabled)
                            .multilineTextAlignment(.center)
                            .accessibilityIdentifier("invite-code")
                    }
                    Text("Works once, until \(Date(timeIntervalSince1970: Double(shown.expires) / 1000).formatted(date: .omitted, time: .shortened)). Don't send it through the shared folder.")
                        .font(.footnote).foregroundStyle(Theme.muted)
                    if shown.typable {
                        Button("Copy code") { UIPasteboard.general.string = shown.invite.code }
                            .accessibilityIdentifier("invite-copy")
                    }
                    Button("Cancel the code", role: .destructive) { onCancel() }
                        .accessibilityIdentifier("invite-cancel")
                }
                .padding()
            }
            .navigationTitle(shown.title)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }

    static func qr(_ text: String) -> UIImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(text.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// Joining: scan the invite's QR code, or type the code under it.
struct JoinSheet: View {
    let kind: Character
    let onCode: (String) -> Void
    @State private var typed = ""
    @State private var scanning = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("On the other \(kind == "c" ? "phone" : "device"), create the connection; it shows a code. Scan it here, or type the code shown under it.")
                        .foregroundStyle(Theme.muted)
                    if CodeScanner.supported {
                        Button(scanning ? "Scanning…" : "Scan") {
                            Task { scanning = await CodeScanner.requestCamera() }
                        }
                        .accessibilityIdentifier("join-scan")
                    }
                }
                if scanning {
                    Section {
                        CodeScanner { code in
                            if LinkInvite.parse(code) != nil || EasyCode.parse(code) != nil {
                                scanning = false
                                onCode(code)
                            }
                        }
                        .frame(height: 280)
                    }
                }
                Section("Type the code") {
                    TextField("ABCD-EFGH-…", text: $typed)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("invite-field")
                    Button("Next") { onCode(typed) }
                        .disabled(typed.trimmingCharacters(in: .whitespaces).isEmpty)
                        .accessibilityIdentifier("invite-next")
                }
            }
            .navigationTitle("Scan their code")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}

/// Files' folder picker (the folder is reached later through a bookmark).
struct FolderPicker: UIViewControllerRepresentable {
    let onPick: (URL?) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let p = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
        p.delegate = context.coordinator
        return p
    }

    func updateUIViewController(_ vc: UIDocumentPickerViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPick: (URL?) -> Void
        init(onPick: @escaping (URL?) -> Void) { self.onPick = onPick }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onPick(urls.first) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { onPick(nil) }
    }
}

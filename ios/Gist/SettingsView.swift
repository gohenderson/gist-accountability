import GistCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// A backup file, for the share sheet and the file picker.
struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.yaml, .plainText, .json, .data] }
    static var writableContentTypes: [UTType] { [.yaml] }

    var text: String

    init(text: String) {
        self.text = text
    }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents, let text = String(data: data, encoding: .utf8) else {
            throw BackupError("That file couldn't be read.")
        }
        self.text = text
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

/// Settings, as on Android, in two parts. This profile: a link to its page (picture, name,
/// deleting it) and how Gist looks in it (synced to your devices). This device: its name (as
/// your other devices list it), whether it rings, its Gist folder, automatic connections, and
/// stopping syncing with your devices. Connections links to the This device part until it's
/// named ([toDevice]).
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    var toDevice = false
    private var session: ProfileSession { .shared }
    @State private var deviceName = ""
    @State private var picking = false
    @State private var confirmLeave = false
    @State private var message: String?

    private var parts: SyncParts { model.sync }
    private var auto: AutoConnections { .shared }

    var body: some View {
        let _ = model.syncRevision
        let _ = session.pictureRevision
        let d = parts.devices
        let p = session.currentProfile
        ScrollViewReader { proxy in
            Form {
                Section {
                    NavigationLink(value: Route.profile) {
                        HStack(spacing: 14) {
                            ProfileAvatar(profile: p, size: 44)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(p.name).font(.headline).accessibilityIdentifier("settings-profile-name")
                                Text("Picture, name, your name for people, deleting it").font(.footnote).foregroundStyle(Theme.muted)
                            }
                        }
                    }
                    .accessibilityIdentifier("settings-profile")
                    Picker("Appearance", selection: Binding(get: { model.theme }, set: { model.setTheme($0) })) {
                        Text("System").tag(AppModel.themeSystem)
                        Text("Light").tag(AppModel.themeLight)
                        Text("Dark").tag(AppModel.themeDark)
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("appearance")
                } header: {
                    Text("This profile").font(.headline).foregroundStyle(.primary).textCase(nil)
                        .accessibilityIdentifier("settings-profile-part")
                }

                Section {
                    TextField(d.name, text: $deviceName)
                        .onSubmit { saveName() }
                        .accessibilityIdentifier("device-name")
                } header: {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("This device").font(.headline).foregroundStyle(.primary).textCase(nil)
                            .accessibilityIdentifier("settings-device")
                        Text("Name")
                    }
                } footer: {
                    Text("How your other devices list this one.")
                }
                .id("device")
                Section {
                    Toggle("Ring on this device", isOn: Binding(get: { model.ringHere }, set: { model.setRingHere($0) }))
                        .accessibilityIdentifier("ring-here")
                } footer: {
                    Text(model.ringHere ? "For this profile." : "For this profile. Check-ins don't ring here: they remind quietly and wait on the start page, where you can still check in or dismiss them.")
                }
                syncing(d)

                #if DEBUG
                if SyncthingEngine.available {
                    Section {
                        NavigationLink("Syncthing") { SyncthingView() }
                            .accessibilityIdentifier("syncthing-experiment")
                    } footer: {
                        Text("Debug builds: Gist's own Syncthing, by hand.")
                    }
                }
                #endif
            }
            .onAppear {
                deviceName = d.named ? d.name : ""
                if toDevice { Task { try? await Task.sleep(for: .milliseconds(300)); withAnimation { proxy.scrollTo("device", anchor: .top) } } }
            }
        }
        .navigationTitle("Settings")
        .pageBar()
        .onDisappear { saveName() }
        .sheet(isPresented: $picking) {
            FolderPicker { url in
                picking = false
                guard let url else { return }
                guard let loc = try? FolderAccess.remember(url) else {
                    message = "Gist couldn't keep that folder. Try another."
                    return
                }
                parts.gistFolder.picked = loc
                model.syncNow()
            }
        }
        .confirmationDialog("Stop syncing here?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Stop", role: .destructive) { model.leaveDevices() }
        } message: {
            Text("Everything stays on this device; it stops keeping in step with your others, and they stop listing it.")
        }
        .alert("This device", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(message ?? "")
        }
    }

    private func syncing(_ d: Devices) -> some View {
        Section {
            if let root = parts.gistFolder.root {
                Text("Folder: \(FolderAccess.place(root))").font(.footnote).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("gist-folder")
            }
            if parts.connections.all.isEmpty && d.folder == nil && parts.gistFolder.waiting == nil {
                if parts.gistFolder.picked == nil {
                    Button("Use a folder from another app…") { picking = true }
                        .accessibilityIdentifier("gist-folder-pick")
                } else {
                    Button("Use the Gist folder instead") { parts.gistFolder.picked = nil; model.syncNow() }
                        .accessibilityIdentifier("gist-folder-reset")
                }
            }
            if auto.isOn {
                Text((auto.status ?? "Automatic connections are on.")
                     + (auto.lastSync.map { " · last synced \($0.formatted(date: .omitted, time: .shortened))" } ?? ""))
                    .font(.footnote).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("easy-status")
                Button("Turn off automatic connections") { Task { await auto.setOn(false) } }
                    .accessibilityIdentifier("easy-off")
            } else {
                Text("Automatic connections are off.").font(.footnote).foregroundStyle(Theme.muted)
                    .accessibilityIdentifier("easy-status")
            }
            if d.folder != nil {
                Button("Stop syncing with your devices", role: .destructive) { confirmLeave = true }
                    .accessibilityIdentifier("devices-leave")
            }
        } header: {
            Text("Syncing")
        } footer: {
            Text("Share each folder in it (My devices, or one in People) with a sync app of your choice, not the folder itself. In Files it's under On My \(UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone") → Gist.")
        }
    }

    private func saveName() {
        let d = parts.devices
        let n = deviceName.trimmingCharacters(in: .whitespaces)
        if n != (d.named ? d.name : "") { model.setDeviceName(n) }
    }
}

/// About · Donate, as on Android: what Gist is and its version, privacy, a way to donate, the
/// source code, and the license.
struct AboutView: View {
    @State private var taps = 0
    @State private var hint: String?

    private var version: String {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "dev"
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return b.isEmpty ? v : "\(v) (\(b))"
    }

    private static let repo = "https://github.com/gohenderson/gist-accountability"

    var body: some View {
        Form {
            Section {
                Text("Alarms that won't stop until you check in.").font(.headline)
                Text("Each check-in goes off when it matters (at a time, at a place, or partway into a run) and holds you to it: math, a scan or yes/no questions before it lets you go. It keeps a simple log, so you see the gist of how your habits are going.")
                    .foregroundStyle(Theme.muted)
                LabeledContent("Version", value: version).accessibilityIdentifier("about-version")
            }

            Section("Privacy") {
                Text("Gist has no servers and no accounts. Your check-ins and answers stay on this phone, and only leave it when you export a backup or a CSV, share a folder yourself, or make an automatic connection. Automatic connections run Syncthing inside Gist: it sends your shared folders only to the devices you connect, encrypted, and sends no usage or crash reports. The links below open your browser.")
                    .accessibilityIdentifier("about-privacy")
            }

            Section("Support Gist") {
                Text("Gist is free and open source. If it helps you, consider a donation.")
                Link("♥ Donate", destination: URL(string: Self.repo + "#donate")!)
                    .accessibilityIdentifier("donate")
            }

            Section("Source code") {
                Text("Read every line, build it yourself, or report a problem.")
                Link("Source code on GitHub", destination: URL(string: Self.repo)!)
                    .accessibilityIdentifier("source")
                Link("Report a problem", destination: URL(string: Self.repo + "/issues")!)
            }

            Section("License") {
                Text("Gist is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License, version 3 or (at your option) any later version. It comes with ABSOLUTELY NO WARRANTY.")
                    .accessibilityIdentifier("license-notice")
                Link("Read the license", destination: URL(string: Self.repo + "/blob/main/LICENSE")!)
                    .accessibilityIdentifier("license")
                if SyncthingEngine.available {
                    Text("Automatic connections use Syncthing (syncthing.net), © the Syncthing contributors, under the Mozilla Public License 2.0, unchanged. Gist's way of running it inside the app is modelled on Sushitrain's. Their source and licenses:")
                        .font(.footnote)
                        .foregroundStyle(Theme.muted)
                        .accessibilityIdentifier("syncthing-notice")
                    Link("Syncthing on GitHub", destination: URL(string: "https://github.com/syncthing/syncthing")!)
                        .accessibilityIdentifier("syncthing-source")
                    Link("Sushitrain on GitHub", destination: URL(string: "https://github.com/pixelspark/sushitrain")!)
                }
            }
        }
        .navigationTitle("About Gist")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Text("About Gist").font(.headline)
                    .contentShape(Rectangle())
                    .onTapGesture { tapped() }
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("about-header")
            }
        }
        .pageBar()
        .overlay(alignment: .bottom) {
            if let hint {
                Text(hint)
                    .font(.footnote)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.bottom, 24)
                    .accessibilityIdentifier("developer-hint")
                    .transition(.opacity)
            }
        }
    }

    /// Seven taps on the title turn developer mode on (Diagnostics in the menu).
    private func tapped() {
        if DeveloperMode.isOn { return say("Developer mode is already on: Diagnostics is in the menu.") }
        taps += 1
        let left = DeveloperMode.taps - taps
        if left <= 0 {
            DeveloperMode.isOn = true
            NavMenu.shared.developerChanged()
            taps = 0
            say("Developer mode is on: Diagnostics is in the menu.")
        } else if left <= 3 {
            say("\(left) more \(left == 1 ? "tap" : "taps") for developer mode")
        }
    }

    private func say(_ text: String) {
        withAnimation { hint = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            if hint == text { withAnimation { hint = nil } }
        }
    }
}

/// The results spreadsheet, for the file panel.
struct CSVDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.commaSeparatedText] }
    var text: String

    init(text: String) { self.text = text }

    init(configuration: ReadConfiguration) throws {
        text = String(decoding: configuration.file.regularFileContents ?? Data(), as: UTF8.self)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

/// Backup: export and import (the same files as the Android app's), and the results as a
/// spreadsheet.
struct BackupView: View {
    @Environment(AppModel.self) private var model
    @State private var choosingExport = false
    @State private var exporting: BackupDocument?
    @State private var exportName = "gist-backup.yaml"
    @State private var importing = false
    @State private var imported: Backup.Contents?
    @State private var csv: CSVDocument?

    var body: some View {
        Form {
            Section {
                Button("Export backup…") { choosingExport = true }
                    .accessibilityIdentifier("export")
                Button("Import backup…") { importing = true }
                    .accessibilityIdentifier("import")
            } footer: {
                Text("Choose which check-ins go in or come in, with their history or without. It's the same format as Gist for Android, so a backup moves between phones either way.")
            }

            Section {
                Button("Export results (CSV)…") { csv = CSVDocument(text: ResultsCSV.make(model.data)) }
                    .accessibilityIdentifier("export-csv")
            } header: {
                Text("Spreadsheet")
            } footer: {
                Text("Every result as a CSV file: one row per day, check-in and time.")
            }
            // On the section: the page's own file panel is the backup's.
            .fileExporter(isPresented: Binding(get: { csv != nil }, set: { if !$0 { csv = nil } }),
                          document: csv, contentType: .commaSeparatedText, defaultFilename: "gist-log-\(Days.today()).csv") { result in
                if case .failure(let error) = result { model.notice = "Couldn't save the spreadsheet: \(error.localizedDescription)" }
            }
        }
        .navigationTitle("Backup")
        .pageBar()
        .sheet(isPresented: $choosingExport) {
            ExportChoicesView { choices in
                do {
                    exportName = model.backupName(choices)
                    let text = try model.backupText(choices)
                    // After the sheet has gone, or the file panel won't show.
                    Task {
                        try? await Task.sleep(for: .milliseconds(500))
                        exporting = BackupDocument(text: text)
                    }
                } catch {
                    model.notice = "Couldn't make the backup: \(error)"
                }
            }
        }
        .sheet(isPresented: Binding(get: { imported != nil }, set: { if !$0 { imported = nil } })) {
            if let imported { ImportChoicesView(contents: imported) }
        }
        .fileExporter(isPresented: Binding(get: { exporting != nil }, set: { if !$0 { exporting = nil } }),
                      document: exporting, contentType: .yaml, defaultFilename: exportName) { result in
            if case .failure(let error) = result { model.notice = "Couldn't save the backup: \(error.localizedDescription)" }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: BackupDocument.readableContentTypes) { result in
            switch result {
            case .success(let url):
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                do {
                    let text = try String(contentsOf: url, encoding: .utf8)
                    let contents = try Backup.parse(text)
                    Task {
                        try? await Task.sleep(for: .milliseconds(500))
                        imported = contents
                    }
                } catch let e as BackupError {
                    model.notice = e.message
                } catch {
                    model.notice = "That file couldn't be read: \(error.localizedDescription)"
                }
            case .failure(let error):
                model.notice = error.localizedDescription
            }
        }
    }
}

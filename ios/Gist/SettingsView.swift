import GistCore
import SwiftUI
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

/// Profile settings: how Gist looks in this profile (synced to your devices). This device's
/// own settings, Backup, Connections and About are pages of their own, in the menu; profiles
/// are on the profile page.
struct SettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Form {
            Section {
                Picker("Appearance", selection: Binding(get: { model.theme }, set: { model.setTheme($0) })) {
                    Text("System").tag(AppModel.themeSystem)
                    Text("Light").tag(AppModel.themeLight)
                    Text("Dark").tag(AppModel.themeDark)
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("appearance")
            } header: {
                Text("Appearance")
            }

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
        .navigationTitle("Profile settings")
        .pageBar()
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

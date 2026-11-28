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

/// Settings: how Gist looks, and your profiles. (Backup, Connections and About are pages of
/// their own, in the menu.)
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

            ProfilesSection()

            if SyncthingEngine.available {
                Section {
                    NavigationLink("Syncthing (experiment)") { SyncthingSpikeView() }
                        .accessibilityIdentifier("syncthing-experiment")
                } footer: {
                    Text("Gist's own Syncthing, for trying out automatic connections on the iPhone.")
                }
            }
        }
        .navigationTitle("Settings")
        .pageBar()
    }
}

/// About · Donate: the version, privacy, links and the license.
struct AboutView: View {
    private var version: String {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "dev"
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return b.isEmpty ? v : "\(v) (\(b))"
    }

    var body: some View {
        Form {
            Section {
                LabeledContent("Version", value: version)
                Text("Alarms that make you follow through. No ads, no accounts, no tracking: your data stays on your phone.")
                    .foregroundStyle(Theme.muted)
                Link("Source code", destination: URL(string: "https://github.com/gohenderson/gist-accountability")!)
                Link("Report a problem", destination: URL(string: "https://github.com/gohenderson/gist-accountability/issues")!)
                Link("Donate", destination: URL(string: "https://github.com/gohenderson/gist-accountability#donate")!)
                    .accessibilityIdentifier("donate")
            }

            Section {
                Text("Gist is free software under the GNU General Public License, version 3 or later. It comes with ABSOLUTELY NO WARRANTY.")
                    .font(.footnote)
                    .foregroundStyle(Theme.muted)
                Link("Read the license", destination: URL(string: "https://github.com/gohenderson/gist-accountability/blob/main/LICENSE")!)
            }

            if SyncthingEngine.available {
                Section {
                    Text("Automatic connections use Syncthing (syncthing.net), © the Syncthing contributors, under the Mozilla Public License 2.0, unchanged. Gist's way of running it inside the app is modelled on Sushitrain's. Their source and licenses:")
                        .font(.footnote)
                        .foregroundStyle(Theme.muted)
                        .accessibilityIdentifier("syncthing-notice")
                    Link("Syncthing on GitHub", destination: URL(string: "https://github.com/syncthing/syncthing")!)
                    Link("Sushitrain on GitHub", destination: URL(string: "https://github.com/pixelspark/sushitrain")!)
                }
            }
        }
        .navigationTitle("About")
        .pageBar()
    }
}

/// Backup: export and import (the same files as the Android app's).
struct BackupView: View {
    @Environment(AppModel.self) private var model
    @State private var choosingExport = false
    @State private var exporting: BackupDocument?
    @State private var exportName = "gist-backup.yaml"
    @State private var importing = false
    @State private var imported: Backup.Contents?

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

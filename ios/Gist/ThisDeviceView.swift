import GistCore
import SwiftUI
import UIKit

/// This device, as on Android: its name (as your other devices list it), whether it rings, its
/// Gist folder, automatic connections, and stopping syncing with your devices. In the ☰ menu,
/// and linked from the top of Connections until it's set up.
struct ThisDeviceView: View {
    @Environment(AppModel.self) private var model
    @State private var deviceName = ""
    @State private var picking = false
    @State private var confirmLeave = false
    @State private var message: String?

    private var parts: SyncParts { model.sync }
    private var auto: AutoConnections { .shared }

    var body: some View {
        let _ = model.syncRevision
        let d = parts.devices
        Form {
            Section {
                TextField(d.name, text: $deviceName)
                    .onSubmit { saveName() }
                    .accessibilityIdentifier("device-name")
            } header: {
                Text("Name")
            } footer: {
                Text("How your other devices list this one.")
            }
            Section {
                Toggle("Ring on this device", isOn: Binding(get: { model.ringHere }, set: { model.setRingHere($0) }))
                    .accessibilityIdentifier("ring-here")
                if !model.ringHere {
                    Text("Check-ins don't ring here: they remind quietly and wait on the start page, where you can still check in or dismiss them.")
                        .font(.footnote).foregroundStyle(Theme.muted)
                }
            }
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
        .navigationTitle("This device")
        .pageBar()
        .onAppear { deviceName = d.named ? d.name : "" }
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

    private func saveName() {
        let d = parts.devices
        let n = deviceName.trimmingCharacters(in: .whitespaces)
        if n != (d.named ? d.name : "") {
            d.name = n
            model.syncSoon()
        }
    }
}

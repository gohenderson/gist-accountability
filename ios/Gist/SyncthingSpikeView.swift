import GistCore
import SwiftUI
import UIKit

/// Settings → Syncthing (debug builds, as Android's Syncthing card): start and stop Gist's own
/// Syncthing by hand, and see its version, device ID, how long it took to start and how much
/// memory Gist uses. Automatic connections themselves are on the Connections page.
struct SyncthingSpikeView: View {
    private var engine: SyncthingEngine { .shared }
    @State private var deviceId = ""
    @State private var connected: Set<String> = []
    @State private var memory: Double?
    @State private var problem: String?

    var body: some View {
        Form {
            Section {
                LabeledContent("Built in", value: SyncthingEngine.builtInVersion ?? "No")
                    .accessibilityIdentifier("syncthing-version")
                if !SyncthingEngine.available {
                    Text("This build doesn't include Syncthing.").foregroundStyle(Theme.muted)
                        .accessibilityIdentifier("syncthing-unavailable")
                }
                if let mb = SyncthingEngine.programMB() {
                    LabeledContent("Gist's program", value: String(format: "%.1f MB", mb))
                }
            } footer: {
                Text("Gist's own Syncthing, for automatic connections. It runs while Gist is open and automatic connections are on.")
            }

            if SyncthingEngine.available {
                Section {
                    if engine.running {
                        Button("Stop", role: .destructive) { Task { await engine.stop(); deviceId = ""; connected = [] } }
                            .accessibilityIdentifier("syncthing-stop")
                    } else {
                        Button(engine.starting ? "Starting…" : "Start") { start() }
                            .disabled(engine.starting)
                            .accessibilityIdentifier("syncthing-start")
                    }
                    if let s = engine.startSeconds {
                        LabeledContent("Started in", value: String(format: "%.1f s", s)).accessibilityIdentifier("syncthing-start-time")
                    }
                    if let memory {
                        LabeledContent("Memory now", value: String(format: "%.0f MB", memory))
                    }
                    if !deviceId.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Device ID").font(.footnote).foregroundStyle(Theme.muted)
                            Text(deviceId).font(.system(.footnote, design: .monospaced)).textSelection(.enabled)
                                .accessibilityIdentifier("syncthing-device-id")
                            if let qr = InviteSheet.qr(deviceId) {
                                Image(uiImage: qr).interpolation(.none).resizable().scaledToFit().frame(maxWidth: 180)
                                    .accessibilityLabel("Device ID QR code")
                            }
                            Button("Copy") { UIPasteboard.general.string = deviceId }
                        }
                        LabeledContent("Connected to", value: "\(connected.count) \(connected.count == 1 ? "device" : "devices")")
                            .accessibilityIdentifier("syncthing-connected")
                    }
                    if let p = problem ?? engine.lastError {
                        Text(p).foregroundStyle(Theme.bad).accessibilityIdentifier("syncthing-problem")
                    }
                } header: {
                    Text("Gist's Syncthing")
                }

            }
        }
        .navigationTitle("Syncthing")
        .navigationBarTitleDisplayMode(.inline)
        .pageBar()
        .task {
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(for: .seconds(3))
            }
        }
    }

    private func start() {
        problem = nil
        Task {
            do {
                try await engine.start()
                await refresh()
            } catch {
                problem = "\(error)"
            }
        }
    }

    private func refresh() async {
        memory = SyncthingEngine.memoryMB()
        guard let api = engine.api else { return }
        if deviceId.isEmpty { deviceId = (try? await api.deviceId()) ?? "" }
        connected = (try? await api.connected()) ?? connected
    }
}

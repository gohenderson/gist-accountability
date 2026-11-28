import GistCore
import SwiftUI
import UIKit

/// Settings → Syncthing (experiment): start and stop Gist's own Syncthing by hand, and see its
/// version, device ID, how long it took to start and how much memory Gist uses; and reach a
/// Gist for Android showing an automatic code, as far as reading what it says it is (its
/// preview). Phase 5 of the iPhone plan (ios/SYNCTHING.md); automatic connections themselves
/// are phase 6.
struct SyncthingSpikeView: View {
    private var engine: SyncthingEngine { .shared }
    @State private var deviceId = ""
    @State private var connected: Set<String> = []
    @State private var memory: Double?
    @State private var problem: String?
    @State private var scanning = false
    @State private var reaching: EasyCode?
    @State private var reachState = ""
    @State private var preview: ConnectPreview?
    @State private var reachTask: Task<Void, Never>?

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
                Text("An experiment: Syncthing inside Gist, for automatic connections later. It runs only while Gist is open, and only while you start it here.")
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

                if engine.running {
                    Section {
                        Button("Reach an automatic code…") { scanning = true }
                            .accessibilityIdentifier("syncthing-reach")
                        if let reaching {
                            Text(reachState).accessibilityIdentifier("syncthing-reach-state")
                            if let preview {
                                Text("It says: \(preview.name ?? "no name") · \(preview.device ?? "no device")")
                                    .accessibilityIdentifier("syncthing-preview")
                                if !preview.sample.isEmpty {
                                    Text(preview.sample.map { "• \($0)" }.joined(separator: "\n")).foregroundStyle(Theme.muted)
                                }
                            }
                            Button("Not this one (ends the test)", role: .destructive) { answerNo(reaching) }
                            Button("Drop it") { drop(reaching) }
                        }
                    } header: {
                        Text("Reach Gist for Android")
                    } footer: {
                        Text("On the Android phone: Connections → New connection → It's my device (or Another person) → Create → Automatic. Scan its code here: this iPhone reaches it and reads what it says it is. Not this one tells it no, so it cancels its code.")
                    }
                }
            }
        }
        .navigationTitle("Syncthing (experiment)")
        .navigationBarTitleDisplayMode(.inline)
        .pageBar()
        .task {
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(for: .seconds(3))
            }
        }
        .sheet(isPresented: $scanning) {
            JoinSheet(kind: "d") { text in
                scanning = false
                guard let code = EasyCode.parse(text) else {
                    problem = "That isn't an automatic connection's code."
                    return
                }
                reach(code)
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

    // MARK: Reaching an automatic code (as Android's EasyConnect.reach, then its preview)

    private func setupDir(_ id: String) -> URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("syncthing-setup", isDirectory: true).appendingPathComponent(id, isDirectory: true)
    }

    private func reach(_ code: EasyCode) {
        guard let api = engine.api else { return }
        reaching = code
        preview = nil
        reachState = "Reaching it…"
        reachTask?.cancel()
        reachTask = Task {
            let tag = EasyIds.tag(code.invite.token)
            let id = EasyIds.setupId(tag)
            let dir = setupDir(id)
            do {
                try? FileManager.default.removeItem(at: dir)
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                try await api.setName(tag)
                try await api.addDevice(code.deviceId, name: "Gist")
                try await api.shareFolder(id, label: "Gist · setting up", path: dir.path, devices: [code.deviceId])
            } catch {
                reachState = "Couldn't set it up: \(error)"
                return
            }
            let began = Date()
            while !Task.isCancelled, Date().timeIntervalSince(began) < 120 {
                let on = (try? await api.connected())?.contains(code.deviceId) == true
                if let data = try? Data(contentsOf: dir.appendingPathComponent(Handshake.offer)),
                   let p = ConnectPreview.decode(String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)) {
                    preview = p
                    reachState = String(format: "Reached it in %.0f s, and it said what it is:", Date().timeIntervalSince(began))
                    return
                }
                reachState = on ? "Connected; waiting for what it says it is…" : "Reaching it… (keep Gist open on both)"
                try? await Task.sleep(for: .seconds(1))
            }
            if !Task.isCancelled { reachState = "Couldn't reach it in 2 minutes." }
        }
    }

    /// Tells it no (the answer file Android waits for), then drops the setup folder.
    private func answerNo(_ code: EasyCode) {
        guard let api = engine.api else { return }
        reachTask?.cancel()
        reachState = "Telling it…"
        Task {
            let id = EasyIds.setupId(EasyIds.tag(code.invite.token))
            if let me = try? await api.deviceId() {
                let answer = JSONObject([("device", .string(me)), ("answer", .string("no"))])
                try? JSONText.data(answer).write(to: setupDir(id).appendingPathComponent(Handshake.answerFile(me)))
                try? await api.scan(id)
            }
            let began = Date()
            var heard = false
            while Date().timeIntervalSince(began) < 30, !heard {
                try? await Task.sleep(for: .seconds(1))
                heard = ((try? await api.completion(id, code.deviceId)) ?? 0) >= 100
            }
            await dropAll(code)
            reachState = heard ? "It heard: its code is cancelled." : "It didn't hear in time: its code runs out by itself."
        }
    }

    private func drop(_ code: EasyCode) {
        reachTask?.cancel()
        Task {
            await dropAll(code)
            reaching = nil
            preview = nil
        }
    }

    private func dropAll(_ code: EasyCode) async {
        guard let api = engine.api else { return }
        let id = EasyIds.setupId(EasyIds.tag(code.invite.token))
        try? await api.removeFolder(id)
        try? await api.removeDevice(code.deviceId)
        try? FileManager.default.removeItem(at: setupDir(id))
    }
}

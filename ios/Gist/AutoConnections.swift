import BackgroundTasks
import Foundation
import GistCore
import Observation
import UIKit

/// Automatic connections on the iPhone, as on Android (EasyConnect.kt and SyncthingService): when
/// they're on, Gist's own Syncthing runs while Gist is open, and every few seconds Gist lets in
/// the devices its open codes were shown to, finishes a join waiting for its folder, and keeps
/// your devices and connections in step. iOS doesn't keep apps running, so it syncs while Gist
/// is open, for a little while after you leave it, and when iOS gives Gist a background refresh.
@MainActor
@Observable
final class AutoConnections {
    static let shared = AutoConnections()
    /// Whether they're on, for every profile (as Android's "easyConnect" state).
    static let onKey = "easyConnect"
    /// The background refresh Gist asks iOS for (BGTaskSchedulerPermittedIdentifiers).
    static let refreshTask = "dev.gist.checkin.sync"

    private(set) var isOn: Bool = AppDB.shared.state(AutoConnections.onKey) == "1"
    /// What the status line says (nil while Syncthing isn't running).
    private(set) var status: String?
    /// When it last synced with Syncthing running (the status line says so).
    private(set) var lastSync: Date?
    @ObservationIgnored private var ticking = false

    var engine: SyncthingEngine { .shared }
    var api: SyncthingAPI? { engine.api }

    /// Can this build make automatic connections (it has Syncthing)?
    var available: Bool { SyncthingEngine.available }

    func setOn(_ on: Bool) async {
        isOn = on
        AppDB.shared.setState(Self.onKey, on ? "1" : nil)
        if on {
            _ = try? await ensureRunning()
            scheduleRefresh()
        } else {
            await engine.stop()
            status = nil
        }
    }

    /// Syncthing running, with every automatic folder's path set again (the app's container
    /// moves between installs). Its API.
    @discardableResult
    func ensureRunning() async throws -> SyncthingAPI {
        if let api = engine.api { return api }
        try await engine.start()
        guard let api = engine.api else { throw SyncthingAPI.Failure(description: "Syncthing didn't start.", status: 0) }
        for m in ProfileSession.shared.all {
            await m.sync.easy.fixPaths(api) { FolderAccess.path($0) }
        }
        return api
    }

    /// Once: open codes, a join waiting for its folder, and syncing, for every profile.
    func tick() async {
        guard isOn, !ticking, let api = try? await ensureRunning() else { return }
        ticking = true
        defer { ticking = false }
        for m in ProfileSession.shared.all {
            for d in await m.sync.easy.tickOffers(api) {
                switch d {
                case .devices:
                    m.sync.devices.cancelInvitation()
                case .person(let link):
                    if let l = m.sync.connections.get(link) { m.cancelPerson(l) }
                }
            }
            m.finishAutoJoin()
            m.syncNow()
        }
        let n = (try? await api.connected().count) ?? 0
        status = EasyConnect.status(connected: n)
        lastSync = Date()
    }

    /// While Gist is open: every few seconds (RootView runs it).
    func run() async {
        while !Task.isCancelled {
            if isOn, UIApplication.shared.applicationState == .active { await tick() }
            try? await Task.sleep(for: .seconds(3))
        }
    }

    /// Gist went to the background: keep syncing for the little while iOS allows, then ask for a
    /// background refresh later.
    func wentToBackground() {
        guard isOn else { return }
        scheduleRefresh()
        var id = UIBackgroundTaskIdentifier.invalid
        id = UIApplication.shared.beginBackgroundTask(withName: "Gist sync") {
            UIApplication.shared.endBackgroundTask(id)
        }
        Task {
            await syncFor(seconds: 20)
            UIApplication.shared.endBackgroundTask(id)
        }
    }

    /// Syncs for up to [seconds], then brings every profile's alarms up to date.
    func syncFor(seconds: Double) async {
        let until = Date().addingTimeInterval(seconds)
        while Date() < until, !Task.isCancelled {
            await tick()
            try? await Task.sleep(for: .seconds(3))
        }
        await ProfileSession.shared.rescheduleAll()
    }

    // MARK: Background refresh

    /// At launch (AppDelegate): what Gist does when iOS gives it a background refresh.
    nonisolated static func registerRefresh() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: refreshTask, using: nil) { task in
            let work = Task { @MainActor in
                await AutoConnections.shared.syncFor(seconds: 25)
                AutoConnections.shared.scheduleRefresh()
                task.setTaskCompleted(success: true)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    /// Asks iOS for a background refresh in a while (it decides when, if at all).
    func scheduleRefresh() {
        guard isOn else { return }
        let r = BGAppRefreshTaskRequest(identifier: Self.refreshTask)
        r.earliestBeginDate = Date().addingTimeInterval(15 * 60)
        try? BGTaskScheduler.shared.submit(r)
    }
}

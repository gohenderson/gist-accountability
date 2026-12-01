import Darwin
import Foundation
import GistCore
import Observation
#if GIST_SYNCTHING
import Gistsync
#endif

/// Syncthing inside Gist, for automatic connections (see ios/SYNCTHING.md). Syncthing is linked
/// in as a library with Gist's bridge (Gistsync.xcframework, built by CI from Syncthing's source
/// and shared/syncthing/gistsync, the same bridge Gist for Android uses) and runs in Gist's own
/// process, only while Gist is open. Gist calls the bridge directly ([api]): Syncthing's GUI and
/// REST API are off, so nothing listens on the phone between Gist and Syncthing.
@MainActor
@Observable
final class SyncthingEngine {
    static let shared = SyncthingEngine()

    /// Whether this build has Syncthing (CI's do; a build without the framework doesn't).
    static var available: Bool {
        #if GIST_SYNCTHING
        return true
        #else
        return false
        #endif
    }

    /// The Syncthing release built in ("v2.1.7"), or nil without it.
    static var builtInVersion: String? {
        #if GIST_SYNCTHING
        return GistsyncVersion()
        #else
        return nil
        #endif
    }

    /// Its own folder: keys, settings and database.
    let home: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("syncthing", isDirectory: true)

    private(set) var running = false
    private(set) var starting = false
    /// How long the last start took, in seconds.
    private(set) var startSeconds: Double?
    private(set) var lastError: String?
    private(set) var api: SyncthingAPI?

    /// Starts Syncthing (off the main thread).
    func start() async throws {
        guard !running, !starting else { return }
        guard Self.available else { throw SyncthingAPI.Failure(description: "This build doesn't include Syncthing.", status: 0) }
        starting = true
        defer { starting = false }
        lastError = nil
        try? FileManager.default.createDirectory(at: home, withIntermediateDirectories: true)
        let home = self.home.path, tmp = FileManager.default.temporaryDirectory.path
        let began = Date()
        do {
            try await Task.detached(priority: .userInitiated) {
                try Self.startLibrary(home: home, tmp: tmp)
            }.value
            #if GIST_SYNCTHING
            api = SyncthingAPI(bridge: GistsyncBridge())
            #endif
            running = true
            startSeconds = Date().timeIntervalSince(began)
        } catch {
            lastError = "\(error)"
            throw error
        }
    }

    nonisolated private static func startLibrary(home: String, tmp: String) throws {
        #if GIST_SYNCTHING
        var error: NSError?
        if !GistsyncStart(home, tmp, &error) {
            throw error ?? SyncthingAPI.Failure(description: "Syncthing didn't start.", status: 0)
        }
        #endif
    }

    /// Shuts Syncthing down (off the main thread).
    func stop() async {
        guard running else { return }
        #if GIST_SYNCTHING
        await Task.detached { GistsyncStop() }.value
        #endif
        api = nil
        running = false
    }

    /// How much memory Gist uses now (its footprint, as Xcode shows it), in MB.
    nonisolated static func memoryMB() -> Double? {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let r = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return r == KERN_SUCCESS ? Double(info.phys_footprint) / 1_048_576 : nil
    }

    /// The size of Gist's program (Syncthing is in it), in MB. (Debug builds keep most of it in
    /// Gist.debug.dylib beside it.)
    nonisolated static func programMB() -> Double? {
        guard let path = Bundle.main.executablePath else { return nil }
        let dir = (path as NSString).deletingLastPathComponent, name = (path as NSString).lastPathComponent
        let files = ((try? FileManager.default.contentsOfDirectory(atPath: dir)) ?? []).filter { $0 == name || $0 == "\(name).debug.dylib" }
        let bytes = files.compactMap { (try? FileManager.default.attributesOfItem(atPath: dir + "/" + $0))?[.size] as? NSNumber }
            .reduce(0.0) { $0 + $1.doubleValue }
        return bytes > 0 ? bytes / 1_048_576 : nil
    }
}

#if GIST_SYNCTHING
/// The bridge's functions (gomobile's names for shared/syncthing/gistsync), for [SyncthingAPI].
final class GistsyncBridge: SyncthingBridge {
    /// A call that returns text, or throws its error.
    private func text(_ call: (NSErrorPointer) -> String?) throws -> String {
        var error: NSError?
        let out = call(&error)
        if let error { throw error }
        return out ?? ""
    }

    /// A call that returns nothing, or throws its error.
    private func run(_ call: (NSErrorPointer) -> Bool) throws {
        var error: NSError?
        if !call(&error) { throw error ?? SyncthingAPI.Failure(description: "Syncthing: the call failed.", status: 0) }
    }

    func deviceID() throws -> String {
        let id: String? = GistsyncDeviceID()
        guard let id, !id.isEmpty else { throw SyncthingAPI.Failure(description: "Syncthing isn't running.", status: 0) }
        return id
    }

    func version() -> String {
        let v: String? = GistsyncVersion()
        return v ?? ""
    }
    func status() throws -> String { try text { GistsyncStatus($0) } }
    func setOptions(_ changes: String) throws { try run { GistsyncSetOptions(changes, $0) } }
    func setName(_ name: String) throws { try run { GistsyncSetName(name, $0) } }
    func devices() throws -> String { try text { GistsyncDevices($0) } }
    func addDevice(_ id: String, name: String, addresses: String) throws { try run { GistsyncAddDevice(id, name, addresses, $0) } }
    func removeDevice(_ id: String) throws { try run { GistsyncRemoveDevice(id, $0) } }
    func folders() throws -> String { try text { GistsyncFolders($0) } }
    func shareFolder(_ id: String, label: String, path: String, devices: String) throws {
        try run { GistsyncShareFolder(id, label, path, devices, $0) }
    }
    func setFolderPath(_ id: String, path: String) throws { try run { GistsyncSetFolderPath(id, path, $0) } }
    func removeFolder(_ id: String) throws { try run { GistsyncRemoveFolder(id, $0) } }
    func pendingDevices() throws -> String { try text { GistsyncPendingDevices($0) } }
    func pendingFolders() throws -> String { try text { GistsyncPendingFolders($0) } }
    func connected() throws -> String { try text { GistsyncConnected($0) } }
    func completion(_ folder: String, device: String) throws -> String { try text { GistsyncCompletion(folder, device, $0) } }
    func scan(_ folder: String) throws { try run { GistsyncScan(folder, $0) } }
}
#endif

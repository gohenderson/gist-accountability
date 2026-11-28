import Darwin
import Foundation
import GistCore
import Observation
import Security
#if GIST_SYNCTHING
import Gistsync
#endif

/// Syncthing inside Gist, for automatic connections (phase 5: an experiment; see
/// ios/SYNCTHING.md). iOS doesn't let an app run a program of its own, so Syncthing is linked
/// in as a library (Gistsync.xcframework, built by CI from Syncthing's source) and runs in
/// Gist's own process, only while Gist is open. As on Android, Gist talks to it only through
/// its REST API on 127.0.0.1, with a key made new for each run ([api]).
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

    /// Starts Syncthing (off the main thread) and waits until its API answers.
    func start() async throws {
        guard !running, !starting else { return }
        guard Self.available else { throw SyncthingAPI.Failure(description: "This build doesn't include Syncthing.", status: 0) }
        starting = true
        defer { starting = false }
        lastError = nil
        try? FileManager.default.createDirectory(at: home, withIntermediateDirectories: true)
        let port = Self.freePort()
        var bytes = [UInt8](repeating: 0, count: 24)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let key = bytes.map { String(format: "%02x", $0) }.joined()
        let home = self.home.path
        let began = Date()
        do {
            try await Task.detached(priority: .userInitiated) {
                try Self.startLibrary(home: home, apiKey: key, port: port)
            }.value
            let api = SyncthingAPI(port: port, apiKey: key)
            var answered = false
            for _ in 0..<120 where !answered {
                answered = await api.ping()
                if !answered { try await Task.sleep(for: .milliseconds(250)) }
            }
            guard answered else { throw SyncthingAPI.Failure(description: "Syncthing didn't answer within 30 seconds.", status: 0) }
            try? await api.noReports()
            self.api = api
            running = true
            startSeconds = Date().timeIntervalSince(began)
        } catch {
            lastError = "\(error)"
            throw error
        }
    }

    nonisolated private static func startLibrary(home: String, apiKey: String, port: Int) throws {
        #if GIST_SYNCTHING
        var error: NSError?
        if !GistsyncStart(home, apiKey, port, &error) {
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

    /// A free port on 127.0.0.1 for its API.
    nonisolated static func freePort() -> Int {
        let s = socket(AF_INET, SOCK_STREAM, 0)
        guard s >= 0 else { return 8384 }
        defer { close(s) }
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr.s_addr = inet_addr("127.0.0.1")
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        let bound = withUnsafeMutablePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { p -> Bool in
                bind(s, p, len) == 0 && getsockname(s, p, &len) == 0
            }
        }
        return bound ? Int(UInt16(bigEndian: addr.sin_port)) : 8384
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

import Foundation

/// Syncthing's REST API, as Gist for Android uses it (SyncthingEngine.kt): the same calls and
/// the same JSON, so both apps set Syncthing up the same way. Syncthing runs inside the app
/// (the Gistsync framework, see ios/SYNCTHING.md) and listens only on 127.0.0.1, with a key
/// made new for each run; [transport] makes the calls (tests answer them themselves).
public final class SyncthingAPI {
    public struct Failure: Error, CustomStringConvertible {
        public let description: String
        public let status: Int

        public init(description: String, status: Int) {
            self.description = description
            self.status = status
        }
    }

    /// Makes a call: method, path (with its query), JSON body; the response's status and body.
    public typealias Transport = (_ method: String, _ path: String, _ body: Data?) async throws -> (Int, Data)

    let transport: Transport

    public init(transport: @escaping Transport) {
        self.transport = transport
    }

    /// The API at 127.0.0.1:[port] with [apiKey], through URLSession.
    public convenience init(port: Int, apiKey: String, session: URLSession = .shared) {
        self.init { method, path, body in
            guard let url = URL(string: "http://127.0.0.1:\(port)\(path)") else { throw Failure(description: "Bad path \(path)", status: 0) }
            var r = URLRequest(url: url, timeoutInterval: 10)
            r.httpMethod = method
            r.setValue(apiKey, forHTTPHeaderField: "X-API-Key")
            if let body {
                r.httpBody = body
                r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            }
            let (data, response) = try await session.data(for: r)
            return ((response as? HTTPURLResponse)?.statusCode ?? 0, data)
        }
    }

    /// A call; its body (an error unless it's 2xx).
    @discardableResult
    public func call(_ method: String, _ path: String, _ body: JSON? = nil) async throws -> Data {
        let (status, data) = try await transport(method, path, body.map { Data(JSONText.string($0).utf8) })
        guard (200...299).contains(status) else {
            throw Failure(description: "Syncthing \(method) \(path): HTTP \(status) \(String(decoding: data, as: UTF8.self))", status: status)
        }
        return data
    }

    func object(_ method: String, _ path: String) async throws -> JSONObject {
        guard let o = JSONText.object(try await call(method, path)) else { throw Failure(description: "Syncthing \(path): not an object", status: 0) }
        return o
    }

    func array(_ path: String) async throws -> [JSON] {
        let data = try await call("GET", path)
        guard let a = (try? JSONText.parse(data))?.arrayValue else {
            throw Failure(description: "Syncthing \(path): not a list", status: 0)
        }
        return a
    }

    // MARK: The system

    public func ping() async -> Bool { (try? await object("GET", "/rest/system/ping"))?.string("ping") == "pong" }

    /// This device's Syncthing ID (what another device adds to reach it).
    public func deviceId() async throws -> String { try await object("GET", "/rest/system/status").string("myID") }

    /// How Syncthing is doing, for Diagnostics: its memory (bytes it holds, and in use),
    /// goroutines and uptime (seconds); nil where it doesn't say.
    public struct Health: Equatable {
        public let memory: Int?
        public let inUse: Int?
        public let goroutines: Int?
        public let uptime: Int?
    }

    public func health() async throws -> Health {
        let o = try await object("GET", "/rest/system/status")
        return Health(memory: o.int("sys"), inUse: o.int("alloc"), goroutines: o.int("goroutines"), uptime: o.int("uptime"))
    }

    /// Syncthing's version, e.g. "v2.1.7".
    public func version() async throws -> String { try await object("GET", "/rest/system/version").string("version") }

    /// Syncthing sends nothing about you to anyone: no usage reports (declined, so it doesn't
    /// ask) and no crash reports.
    public func noReports() async throws {
        try await setOptions(JSONObject([("urAccepted", .int(-1)), ("crashReportingEnabled", .bool(false))]))
    }

    public func setOptions(_ changes: JSONObject) async throws {
        try await call("PATCH", "/rest/config/options", .object(changes))
    }

    // MARK: Devices

    /// Names this device (what other devices see while it waits to be accepted).
    public func setName(_ name: String) async throws {
        try await call("PATCH", "/rest/config/devices/\(try await deviceId())", .object(JSONObject([("name", .string(name))])))
    }

    /// The devices it knows: id → name.
    public func devices() async throws -> [String: String] {
        var out: [String: String] = [:]
        for d in try await array("/rest/config/devices") {
            if let o = d.objectValue { out[o.string("deviceID")] = o.string("name") }
        }
        return out
    }

    /// Adds (or replaces) device [id], reached at [addresses] ("dynamic": found by discovery).
    public func addDevice(_ id: String, name: String, addresses: [String] = ["dynamic"]) async throws {
        try await call("PUT", "/rest/config/devices/\(id)", .object(JSONObject([
            ("deviceID", .string(id)), ("name", .string(name)),
            ("addresses", .array(addresses.map { .string($0) })), ("autoAcceptFolders", .bool(false)),
        ])))
    }

    public func removeDevice(_ id: String) async throws { try await call("DELETE", "/rest/config/devices/\(id)") }

    /// Devices that tried to connect and aren't known yet: id → the name they gave.
    public func pendingDevices() async throws -> [String: String] {
        let o = try await object("GET", "/rest/cluster/pending/devices")
        var out: [String: String] = [:]
        for k in o.keys { out[k] = o.object(k)?.string("name") ?? "" }
        return out
    }

    /// Folders other devices offer that aren't shared with them here (yet): folder id → the ids
    /// of the devices offering it.
    public func pendingFolders() async throws -> [String: [String]] {
        let o = try await object("GET", "/rest/cluster/pending/folders")
        var out: [String: [String]] = [:]
        for k in o.keys { out[k] = o.object(k)?.object("offeredBy")?.keys ?? [] }
        return out
    }

    /// The devices it's connected to right now.
    public func connected() async throws -> Set<String> {
        guard let c = try await object("GET", "/rest/system/connections").object("connections") else { return [] }
        return Set(c.keys.filter { c.object($0)?.bool("connected", false) == true })
    }

    // MARK: Folders

    /// Folder [id]'s settings, or nil if it hasn't got it.
    public func folder(_ id: String) async throws -> JSONObject? {
        do {
            return try await object("GET", "/rest/config/folders/\(id)")
        } catch let f as Failure where f.status == 404 {
            return nil
        }
    }

    /// Adds folder [id] at [path] (send and receive), shared with [devices], or adds [devices]
    /// to it if it's there already (keeping the ones it has).
    public func shareFolder(_ id: String, label: String, path: String, devices: [String] = []) async throws {
        let existing = try await folder(id)
        let have = (existing?.array("devices") ?? []).compactMap { $0.objectValue?.string("deviceID") }
        var all: [String] = []
        for d in have + devices where !all.contains(d) { all.append(d) }
        let list = JSON.array(all.map { .object(JSONObject([("deviceID", .string($0))])) })
        if existing != nil {
            try await call("PATCH", "/rest/config/folders/\(id)", .object(JSONObject([("devices", list)])))
        } else {
            try await call("PUT", "/rest/config/folders/\(id)", .object(JSONObject([
                ("id", .string(id)), ("label", .string(label)), ("path", .string(path)), ("type", .string("sendreceive")),
                ("devices", list), ("fsWatcherEnabled", .bool(true)), ("rescanIntervalS", .int(60)),
            ])))
        }
    }

    /// Each folder's devices: folder id → device ids.
    public func folderDevices() async throws -> [String: [String]] {
        var out: [String: [String]] = [:]
        for f in try await array("/rest/config/folders") {
            guard let o = f.objectValue else { continue }
            out[o.string("id")] = (o.array("devices") ?? []).compactMap { $0.objectValue?.string("deviceID") }
        }
        return out
    }

    /// Each folder's path: folder id → path.
    public func folderPaths() async throws -> [String: String] {
        var out: [String: String] = [:]
        for f in try await array("/rest/config/folders") {
            if let o = f.objectValue { out[o.string("id")] = o.string("path") }
        }
        return out
    }

    /// Moves folder [id] to [path] (the app's container moves between installs).
    public func setFolderPath(_ id: String, _ path: String) async throws {
        try await call("PATCH", "/rest/config/folders/\(id)", .object(JSONObject([("path", .string(path))])))
    }

    /// Stops sharing folder [id] (its files stay where they are).
    public func removeFolder(_ id: String) async throws { try await call("DELETE", "/rest/config/folders/\(id)") }

    /// Asks it to look at folder [id] now.
    public func scan(_ id: String) async throws { try await call("POST", "/rest/db/scan?folder=\(id)") }

    /// How much of folder [folder] device [device] has of ours, 0 to 100.
    public func completion(_ folder: String, _ device: String) async throws -> Double {
        let o = try await object("GET", "/rest/db/completion?folder=\(folder)&device=\(device)")
        return o.double("completion") ?? 0
    }
}

import Foundation

/// The calls Gist's bridge to Syncthing has (shared/syncthing/gistsync: Syncthing linked into the
/// app, Gistsync.xcframework), as the app's `GistsyncBridge` makes them. Lists and maps come
/// back as JSON text; a call that fails throws. Tests stand in for it ([SyncthingAPI]'s tests,
/// EasyConnectTests).
public protocol SyncthingBridge: AnyObject {
    func deviceID() throws -> String
    func version() -> String
    /// {"sys", "alloc", "goroutines", "uptime"}
    func status() throws -> String
    /// A JSON object of the options to change (Syncthing's option keys).
    func setOptions(_ changes: String) throws
    func setName(_ name: String) throws
    /// {"<device ID>": "<name>"}
    func devices() throws -> String
    /// [addresses] is a JSON list.
    func addDevice(_ id: String, name: String, addresses: String) throws
    func removeDevice(_ id: String) throws
    /// {"<folder ID>": {"label", "path", "devices": [device IDs, not this one]}}
    func folders() throws -> String
    /// Adds the folder, or adds [devices] (a JSON list) to it if it's there already.
    func shareFolder(_ id: String, label: String, path: String, devices: String) throws
    func setFolderPath(_ id: String, path: String) throws
    func removeFolder(_ id: String) throws
    /// {"<device ID>": "<the name it gave>"}
    func pendingDevices() throws -> String
    /// {"<folder ID>": [device IDs offering it]}
    func pendingFolders() throws -> String
    /// [device IDs]
    func connected() throws -> String
    /// A number, 0 to 100.
    func completion(_ folder: String, device: String) throws -> String
    func scan(_ folder: String) throws
}

/// Syncthing inside Gist, as automatic connections use it: the same calls Gist for Android makes
/// (SyncthingEngine.kt), through the same bridge, so both apps set Syncthing up the same way.
/// Gist calls the bridge directly: Syncthing's GUI and REST API are off, so nothing listens on
/// the phone between Gist and Syncthing.
public final class SyncthingAPI {
    public struct Failure: Error, CustomStringConvertible {
        public let description: String
        public let status: Int

        public init(description: String, status: Int) {
            self.description = description
            self.status = status
        }
    }

    let bridge: SyncthingBridge

    public init(bridge: SyncthingBridge) {
        self.bridge = bridge
    }

    /// The JSON a call gave, read.
    func parse(_ text: String, _ what: String) throws -> JSON {
        do {
            return try JSONText.parse(text)
        } catch {
            throw Failure(description: "Syncthing \(what): \(text)", status: 0)
        }
    }

    func object(_ text: String, _ what: String) throws -> JSONObject {
        guard let o = try parse(text, what).objectValue else { throw Failure(description: "Syncthing \(what): not an object", status: 0) }
        return o
    }

    func strings(_ json: JSON?) -> [String] { (json?.arrayValue ?? []).compactMap { $0.stringValue } }

    func list(_ items: [String]) -> String { JSONText.string(.array(items.map { .string($0) })) }

    // MARK: The system

    /// This device's Syncthing ID (what another device adds to reach it).
    public func deviceId() async throws -> String { try bridge.deviceID() }

    public struct Health: Equatable {
        public let memory: Int?
        public let inUse: Int?
        public let goroutines: Int?
        public let uptime: Int?
    }

    /// Syncthing's memory and uptime, for Diagnostics.
    public func health() async throws -> Health {
        let o = try object(try bridge.status(), "status")
        return Health(memory: o.int("sys"), inUse: o.int("alloc"), goroutines: o.int("goroutines"), uptime: o.int("uptime"))
    }

    /// Syncthing's version, e.g. "v2.1.7".
    public func version() async throws -> String { bridge.version() }

    /// Changes the options named in [changes] (Syncthing's option keys), keeping the others.
    public func setOptions(_ changes: JSONObject) async throws {
        try bridge.setOptions(JSONText.string(changes))
    }

    // MARK: Devices

    /// Names this device (what other devices see while it waits to be accepted).
    public func setName(_ name: String) async throws { try bridge.setName(name) }

    /// The devices it knows: id → name.
    public func devices() async throws -> [String: String] {
        let o = try object(try bridge.devices(), "devices")
        var out: [String: String] = [:]
        for k in o.keys { out[k] = o.string(k) }
        return out
    }

    /// Adds (or replaces) device [id], reached at [addresses] ("dynamic": found by discovery).
    public func addDevice(_ id: String, name: String, addresses: [String] = ["dynamic"]) async throws {
        try bridge.addDevice(id, name: name, addresses: list(addresses))
    }

    public func removeDevice(_ id: String) async throws { try bridge.removeDevice(id) }

    /// Devices that tried to connect and aren't known yet: id → the name they gave.
    public func pendingDevices() async throws -> [String: String] {
        let o = try object(try bridge.pendingDevices(), "pending devices")
        var out: [String: String] = [:]
        for k in o.keys { out[k] = o.string(k) }
        return out
    }

    /// Folders other devices offer that aren't shared with them here (yet): folder id → the ids
    /// of the devices offering it.
    public func pendingFolders() async throws -> [String: [String]] {
        let o = try object(try bridge.pendingFolders(), "pending folders")
        var out: [String: [String]] = [:]
        for k in o.keys { out[k] = strings(o[k]) }
        return out
    }

    /// The devices it's connected to right now.
    public func connected() async throws -> Set<String> {
        Set(strings(try parse(try bridge.connected(), "connections")))
    }

    // MARK: Folders

    func folders() throws -> JSONObject { try object(try bridge.folders(), "folders") }

    /// Folder [id]'s devices (other than this one), or nil if it hasn't got it.
    public func folder(_ id: String) async throws -> [String]? {
        guard let f = try folders().object(id) else { return nil }
        return strings(f["devices"])
    }

    /// Adds folder [id] at [path] (send and receive), shared with [devices], or adds [devices]
    /// to it if it's there already (keeping the ones it has).
    public func shareFolder(_ id: String, label: String, path: String, devices: [String] = []) async throws {
        try bridge.shareFolder(id, label: label, path: path, devices: list(devices))
    }

    /// Each folder's devices (other than this one): folder id → device ids.
    public func folderDevices() async throws -> [String: [String]] {
        let o = try folders()
        var out: [String: [String]] = [:]
        for k in o.keys { out[k] = strings(o.object(k)?["devices"]) }
        return out
    }

    /// Each folder's path: folder id → path.
    public func folderPaths() async throws -> [String: String] {
        let o = try folders()
        var out: [String: String] = [:]
        for k in o.keys { out[k] = o.object(k)?.string("path") ?? "" }
        return out
    }

    /// Moves folder [id] to [path] (the app's container moves between installs).
    public func setFolderPath(_ id: String, _ path: String) async throws { try bridge.setFolderPath(id, path: path) }

    /// Stops sharing folder [id] (its files stay where they are).
    public func removeFolder(_ id: String) async throws { try bridge.removeFolder(id) }

    /// Asks it to look at folder [id] now.
    public func scan(_ id: String) async throws { try bridge.scan(id) }

    /// How much of folder [folder] device [device] has of ours, 0 to 100.
    public func completion(_ folder: String, _ device: String) async throws -> Double {
        try parse(try bridge.completion(folder, device: device), "completion").doubleValue ?? 0
    }
}

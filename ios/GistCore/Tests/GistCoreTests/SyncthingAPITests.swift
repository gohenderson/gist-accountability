import XCTest
@testable import GistCore

/// Gist's calls to Syncthing through its bridge (shared/syncthing/gistsync, which Gist for
/// Android calls too): what's passed to it, and how its JSON answers are read. The bridge's own
/// Go tests check what Syncthing does with them.
final class SyncthingAPITests: XCTestCase {
    /// Answers with fixed JSON, and records what it's asked.
    final class Fake: SyncthingBridge, @unchecked Sendable {
        var answers: [String: String] = [:]
        var calls: [[String]] = []
        var failing: String?

        var api: SyncthingAPI { SyncthingAPI(bridge: self) }

        private func answer(_ call: String, _ args: String...) throws -> String {
            calls.append([call] + args)
            if call == failing { throw NSError(domain: "go", code: 1, userInfo: [NSLocalizedDescriptionKey: "gistsync: Syncthing isn't running"]) }
            return answers[call] ?? "{}"
        }

        func deviceID() throws -> String { try answer("deviceID") }
        func version() -> String { "v2.1.7" }
        func status() throws -> String { try answer("status") }
        func setOptions(_ changes: String) throws { _ = try answer("setOptions", changes) }
        func setName(_ name: String) throws { _ = try answer("setName", name) }
        func devices() throws -> String { try answer("devices") }
        func addDevice(_ id: String, name: String, addresses: String) throws { _ = try answer("addDevice", id, name, addresses) }
        func removeDevice(_ id: String) throws { _ = try answer("removeDevice", id) }
        func folders() throws -> String { try answer("folders") }
        func shareFolder(_ id: String, label: String, path: String, devices: String) throws {
            _ = try answer("shareFolder", id, label, path, devices)
        }
        func setFolderPath(_ id: String, path: String) throws { _ = try answer("setFolderPath", id, path) }
        func removeFolder(_ id: String) throws { _ = try answer("removeFolder", id) }
        func pendingDevices() throws -> String { try answer("pendingDevices") }
        func pendingFolders() throws -> String { try answer("pendingFolders") }
        func connected() throws -> String { try answer("connected") }
        func completion(_ folder: String, device: String) throws -> String { try answer("completion", folder, device) }
        func scan(_ folder: String) throws { _ = try answer("scan", folder) }
    }

    func testTheSystem() async throws {
        let f = Fake()
        f.answers["deviceID"] = "AAAAAAA-BBBBBBB"
        f.answers["status"] = #"{"sys":73400320,"alloc":20971520,"goroutines":42,"uptime":90}"#
        let id = try await f.api.deviceId()
        XCTAssertEqual(id, "AAAAAAA-BBBBBBB")
        let v = try await f.api.version()
        XCTAssertEqual(v, "v2.1.7")
        let h = try await f.api.health()
        XCTAssertEqual(h, SyncthingAPI.Health(memory: 73_400_320, inUse: 20_971_520, goroutines: 42, uptime: 90))
        try await f.api.setOptions(JSONObject([("relaysEnabled", .bool(false))]))
        XCTAssertEqual(f.calls.last, ["setOptions", #"{"relaysEnabled":false}"#])
    }

    func testDevices() async throws {
        let f = Fake()
        try await f.api.addDevice("THEM", name: "Gist")
        XCTAssertEqual(f.calls.last, ["addDevice", "THEM", "Gist", #"["dynamic"]"#])
        try await f.api.addDevice("THEM", name: "Gist", addresses: ["tcp://127.0.0.1:22001"])
        XCTAssertEqual(f.calls.last?.last.flatMap { try? JSONText.parse($0) }, .array([.string("tcp://127.0.0.1:22001")]))
        try await f.api.setName("gist-ec-abc")
        XCTAssertEqual(f.calls.last, ["setName", "gist-ec-abc"])

        f.answers["devices"] = #"{"ME":"Alex","THEM":"Gist"}"#
        let devices = try await f.api.devices()
        XCTAssertEqual(devices, ["ME": "Alex", "THEM": "Gist"])
        f.answers["connected"] = #"["A"]"#
        let connected = try await f.api.connected()
        XCTAssertEqual(connected, ["A"])
        f.answers["pendingDevices"] = #"{"C":"gist-ec-x"}"#
        let pending = try await f.api.pendingDevices()
        XCTAssertEqual(pending, ["C": "gist-ec-x"])
    }

    func testFolders() async throws {
        let f = Fake()
        try await f.api.shareFolder("gist-hs-x", label: "Gist · setting up", path: "/tmp/x", devices: ["D1", "D2"])
        XCTAssertEqual(f.calls.last, ["shareFolder", "gist-hs-x", "Gist · setting up", "/tmp/x", #"["D1","D2"]"#])

        f.answers["folders"] = #"{"gist-hs-x":{"label":"L","path":"/tmp/x","devices":["D1"]},"gist-devices-g":{"label":"","path":"/p","devices":[]}}"#
        let devices = try await f.api.folderDevices()
        XCTAssertEqual(devices, ["gist-hs-x": ["D1"], "gist-devices-g": []])
        let paths = try await f.api.folderPaths()
        XCTAssertEqual(paths, ["gist-hs-x": "/tmp/x", "gist-devices-g": "/p"])
        let one = try await f.api.folder("gist-hs-x")
        XCTAssertEqual(one, ["D1"])
        let none = try await f.api.folder("nope")
        XCTAssertNil(none)

        f.answers["pendingFolders"] = #"{"gist-hs-y":["D3","D4"]}"#
        let offered = try await f.api.pendingFolders()
        XCTAssertEqual(offered, ["gist-hs-y": ["D3", "D4"]])
        f.answers["completion"] = "87.5"
        let done = try await f.api.completion("gist-hs-x", "D1")
        XCTAssertEqual(done, 87.5)
        XCTAssertEqual(f.calls.last, ["completion", "gist-hs-x", "D1"])
    }

    func testAFailedCallSaysWhy() async {
        let f = Fake()
        f.failing = "devices"
        do {
            _ = try await f.api.devices()
            XCTFail("should have thrown")
        } catch {
            XCTAssertTrue("\(error)".contains("isn't running") || error.localizedDescription.contains("isn't running"))
        }
        f.answers["folders"] = "not json"
        do {
            _ = try await f.api.folderDevices()
            XCTFail("should have thrown")
        } catch let e as SyncthingAPI.Failure {
            XCTAssertTrue(e.description.contains("folders"))
        } catch {
            XCTFail("\(error)")
        }
    }
}

import XCTest
@testable import GistCore

/// Syncthing's REST API, called the way Gist for Android calls it: the same paths and JSON.
final class SyncthingAPITests: XCTestCase {
    /// Answers calls from [routes] ("METHOD path" → status and JSON), and records them.
    final class Fake: @unchecked Sendable {
        var routes: [String: (Int, String)] = [:]
        var calls: [(String, String, JSONObject?)] = []

        var api: SyncthingAPI {
            SyncthingAPI { method, path, body in
                self.calls.append((method, path, JSONText.object(body)))
                let (status, text) = self.routes["\(method) \(path)"] ?? (200, "{}")
                return (status, Data(text.utf8))
            }
        }
    }

    func testTheSystem() async throws {
        let f = Fake()
        f.routes["GET /rest/system/ping"] = (200, #"{"ping":"pong"}"#)
        f.routes["GET /rest/system/status"] = (200, #"{"myID":"AAAAAAA-BBBBBBB"}"#)
        f.routes["GET /rest/system/version"] = (200, #"{"version":"v2.1.7"}"#)
        let ok = await f.api.ping()
        XCTAssertTrue(ok)
        let id = try await f.api.deviceId()
        XCTAssertEqual(id, "AAAAAAA-BBBBBBB")
        let v = try await f.api.version()
        XCTAssertEqual(v, "v2.1.7")
        try await f.api.noReports()
        XCTAssertEqual(f.calls.last?.0, "PATCH")
        XCTAssertEqual(f.calls.last?.1, "/rest/config/options")
        XCTAssertEqual(f.calls.last?.2?.int("urAccepted"), -1)
        XCTAssertEqual(f.calls.last?.2?.bool("crashReportingEnabled", true), false)
    }

    func testDevicesAsAndroidAddsThem() async throws {
        let f = Fake()
        f.routes["GET /rest/system/status"] = (200, #"{"myID":"ME"}"#)
        try await f.api.addDevice("THEM", name: "Gist")
        let add = try XCTUnwrap(f.calls.last)
        XCTAssertEqual(add.0, "PUT")
        XCTAssertEqual(add.1, "/rest/config/devices/THEM")
        XCTAssertEqual(add.2?.string("name"), "Gist")
        XCTAssertEqual(add.2?.array("addresses"), [.string("dynamic")])
        XCTAssertEqual(add.2?.bool("autoAcceptFolders", true), false)
        try await f.api.setName("gist-ec-abc")
        XCTAssertEqual(f.calls.last?.1, "/rest/config/devices/ME")
        XCTAssertEqual(f.calls.last?.2?.string("name"), "gist-ec-abc")

        f.routes["GET /rest/system/connections"] = (200, #"{"connections":{"A":{"connected":true},"B":{"connected":false}}}"#)
        let connected = try await f.api.connected()
        XCTAssertEqual(connected, ["A"])
        f.routes["GET /rest/cluster/pending/devices"] = (200, #"{"C":{"name":"gist-ec-x","time":"now"}}"#)
        let pending = try await f.api.pendingDevices()
        XCTAssertEqual(pending, ["C": "gist-ec-x"])
    }

    func testSharingAFolderAddsOrKeepsDevices() async throws {
        let f = Fake()
        f.routes["GET /rest/config/folders/gist-hs-x"] = (404, "No folder with given ID")
        try await f.api.shareFolder("gist-hs-x", label: "Gist · setting up", path: "/tmp/x", devices: ["D1"])
        let put = try XCTUnwrap(f.calls.last)
        XCTAssertEqual(put.0, "PUT")
        XCTAssertEqual(put.2?.string("type"), "sendreceive")
        XCTAssertEqual(put.2?.string("path"), "/tmp/x")
        XCTAssertEqual(put.2?.array("devices"), [.object(JSONObject([("deviceID", .string("D1"))]))])

        f.routes["GET /rest/config/folders/gist-hs-x"] = (200, #"{"id":"gist-hs-x","devices":[{"deviceID":"D1"}]}"#)
        try await f.api.shareFolder("gist-hs-x", label: "", path: "", devices: ["D2", "D1"])
        let patch = try XCTUnwrap(f.calls.last)
        XCTAssertEqual(patch.0, "PATCH")
        XCTAssertEqual(patch.2?.array("devices")?.compactMap { $0.objectValue?.string("deviceID") }, ["D1", "D2"])
    }

    func testAFailedCallSaysWhy() async {
        let f = Fake()
        f.routes["GET /rest/system/status"] = (403, "Forbidden")
        do {
            _ = try await f.api.deviceId()
            XCTFail("should have thrown")
        } catch let e as SyncthingAPI.Failure {
            XCTAssertEqual(e.status, 403)
            XCTAssertTrue(e.description.contains("Forbidden"))
        } catch {
            XCTFail("\(error)")
        }
    }
}

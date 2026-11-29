import XCTest
@testable import GistCore

/// Automatic connections, against a Syncthing that answers its REST API from memory: the steps
/// Android's EasyConnectTest checks, with the same names and files.
final class EasyConnectTests: XCTestCase {
    /// Syncthing's configuration, in memory, behind its REST API.
    final class FakeSyncthing: @unchecked Sendable {
        let me: String
        var name = ""
        var devices: [String: String] = [:]
        var folders: [String: (path: String, devices: [String])] = [:]
        var pending: [String: String] = [:]
        /// Folders known devices offer that aren't shared with them: folder id → device ids.
        var pendingFolders: [String: [String]] = [:]
        var connected: Set<String> = []
        var completion: Double = 100
        var calls: [String] = []

        init(_ me: String) { self.me = me }

        var api: SyncthingAPI { SyncthingAPI { m, p, b in self.answer(m, p, b.flatMap { JSONText.object($0) }) } }

        func answer(_ method: String, _ full: String, _ body: JSONObject?) -> (Int, Data) {
            calls.append("\(method) \(full)")
            let path = String(full.split(separator: "?").first ?? "")
            func ok(_ j: JSON = .object(JSONObject())) -> (Int, Data) { (200, Data(JSONText.string(j).utf8)) }
            let parts = path.split(separator: "/").map(String.init)
            switch (method, path) {
            case ("GET", "/rest/system/status"): return ok(.object(JSONObject([("myID", .string(me))])))
            case ("GET", "/rest/system/connections"):
                return ok(.object(JSONObject([("connections", .object(JSONObject(connected.sorted().map {
                    ($0, .object(JSONObject([("connected", .bool(true))])))
                })))])))
            case ("GET", "/rest/cluster/pending/devices"):
                return ok(.object(JSONObject(pending.keys.sorted().map { ($0, .object(JSONObject([("name", .string(pending[$0]!))]))) })))
            case ("GET", "/rest/config/folders"):
                return ok(.array(folders.keys.sorted().map { id in
                    .object(JSONObject([("id", .string(id)), ("path", .string(folders[id]!.path)),
                                        ("devices", .array(folders[id]!.devices.map { .object(JSONObject([("deviceID", .string($0))])) }))]))
                }))
            case ("GET", "/rest/config/devices"):
                return ok(.array(devices.keys.sorted().map { .object(JSONObject([("deviceID", .string($0)), ("name", .string(devices[$0]!))])) }))
            case ("GET", "/rest/cluster/pending/folders"):
                return ok(.object(JSONObject(pendingFolders.keys.sorted().map { id in
                    (id, .object(JSONObject([("offeredBy", .object(JSONObject(pendingFolders[id]!.map { ($0, .object(JSONObject())) })))])))
                })))
            case ("GET", "/rest/db/completion"): return ok(.object(JSONObject([("completion", .double(completion))])))
            case ("POST", "/rest/db/scan"): return ok()
            default: break
            }
            if parts.count == 4, parts[1] == "config", parts[2] == "devices" {
                let id = parts[3]
                switch method {
                case "PATCH" where id == me: name = body?.string("name") ?? name; return ok()
                case "PUT":
                    devices[id] = body?.string("name") ?? ""
                    pending[id] = nil
                    return ok()
                case "DELETE": devices[id] = nil; return ok()
                default: break
                }
            }
            if parts.count == 4, parts[1] == "config", parts[2] == "folders" {
                let id = parts[3]
                let list = (body?.array("devices") ?? []).compactMap { $0.objectValue?.string("deviceID") }
                switch method {
                case "GET":
                    guard let f = folders[id] else { return (404, Data("No folder with given ID".utf8)) }
                    return ok(.object(JSONObject([("id", .string(id)), ("path", .string(f.path)),
                                                  ("devices", .array(f.devices.map { .object(JSONObject([("deviceID", .string($0))])) }))])))
                case "PUT": folders[id] = (body?.string("path") ?? "", list); return ok()
                case "PATCH":
                    guard var f = folders[id] else { return (404, Data()) }
                    if body?.has("devices") == true {
                        f.devices = list
                        pendingFolders[id] = pendingFolders[id]?.filter { !list.contains($0) }
                    }
                    if let p = body?.string("path"), !p.isEmpty { f.path = p }
                    folders[id] = f
                    return ok()
                case "DELETE": folders[id] = nil; return ok()
                default: break
                }
            }
            return (404, Data("no route".utf8))
        }
    }

    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("easy-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    private func easy(_ name: String) -> EasyConnect {
        EasyConnect(prefs: MemoryPrefs(), setupRoot: dir.appendingPathComponent("\(name)-handshake"))
    }

    private let invite = LinkInvite(kind: "d", fingerprint: Data(repeating: 3, count: 8), token: Data(repeating: 9, count: 16))

    private func showDevicesCode(_ e: EasyConnect, _ st: FakeSyncthing) async throws -> EasyCode {
        try await e.offerDevices(st.api, invite: invite, until: GistData.nowMs + 900_000, group: "g1",
                                 path: dir.appendingPathComponent("My devices").path, location: "docs:Gist/P#My devices",
                                 label: EasyConnect.devicesLabel("Personal"), preview: ConnectPreview(name: "Alex", device: "iPhone"))
    }

    /// The scanning device asks to connect, going by [tag], and (with [answer]) answers.
    private func scanner(_ st: FakeSyncthing, _ e: EasyConnect, tag: String, answer: String?, device: String = "SCANNER") throws {
        st.pending[device] = tag
        guard let answer else { return }
        let setup = e.setupDir(EasyIds.setupId(tag))
        try JSONText.data(JSONObject([("device", .string(device)), ("answer", .string(answer))]))
            .write(to: setup.appendingPathComponent(Handshake.answerFile(device)))
    }

    func testShowingYourDevicesCodeSharesOnlyTheSetupFolderUntilAYes() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        let code = try await showDevicesCode(e, st)
        let tag = EasyIds.tag(invite.token), setup = EasyIds.setupId(tag)
        XCTAssertEqual(code.deviceId, "ME")
        XCTAssertEqual(code.folderId, "gist-devices-g1")
        XCTAssertNil(code.name)
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, [])
        XCTAssertEqual(st.folders[setup]?.devices, [])
        XCTAssertTrue(e.isAuto("gist-devices-g1"))
        XCTAssertEqual(e.locations["gist-devices-g1"], "docs:Gist/P#My devices")
        // Its preview is in the setup folder, as Android writes it.
        let offer = try String(contentsOf: e.setupDir(setup).appendingPathComponent(Handshake.offer), encoding: .utf8)
        XCTAssertEqual(ConnectPreview.decode(offer)?.name, "Alex")

        // Someone else asking isn't let in; the one going by the tag gets the setup folder only.
        st.pending["STRANGER"] = "gist-ec-other"
        try scanner(st, e, tag: tag, answer: nil)
        _ = await e.tickOffers(st.api)
        XCTAssertEqual(st.folders[setup]?.devices, ["SCANNER"])
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, [])
        XCTAssertNil(st.devices["STRANGER"])
        XCTAssertNil(e.takeResult("gist-devices-g1"))

        // Yes: My devices is shared with it, and the setup folder goes.
        try scanner(st, e, tag: tag, answer: "yes")
        let declined = await e.tickOffers(st.api)
        XCTAssertEqual(declined, [])
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, ["SCANNER"])
        XCTAssertNil(st.folders[setup])
        XCTAssertFalse(FileManager.default.fileExists(atPath: e.setupDir(setup).path))
        XCTAssertEqual(e.takeResult("gist-devices-g1"), "yes")
        XCTAssertNil(e.takeResult("gist-devices-g1"), "once")
        XCTAssertTrue(e.openOffers().isEmpty)
    }

    func testANoWithdrawsTheCode() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        _ = try await showDevicesCode(e, st)
        let tag = EasyIds.tag(invite.token)
        try scanner(st, e, tag: tag, answer: nil)
        _ = await e.tickOffers(st.api)
        try scanner(st, e, tag: tag, answer: "no")
        let declined = await e.tickOffers(st.api)
        XCTAssertEqual(declined, [.devices])
        XCTAssertEqual(e.takeResult("gist-devices-g1"), "no")
        XCTAssertNil(st.devices["SCANNER"], "it shares nothing now")
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, [])
    }

    func testAnAnswerFromADeviceThatWasntLetInIsIgnored() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        _ = try await showDevicesCode(e, st)
        let tag = EasyIds.tag(invite.token)
        // An answer file in the folder, but its device never asked by the tag.
        try JSONText.data(JSONObject([("device", .string("NOBODY")), ("answer", .string("yes"))]))
            .write(to: e.setupDir(EasyIds.setupId(tag)).appendingPathComponent(Handshake.answerFile("NOBODY")))
        _ = await e.tickOffers(st.api)
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, [])
        XCTAssertNil(e.takeResult("gist-devices-g1"))
    }

    func testAPersonsCodeAndTheirNo() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        let inv = LinkInvite(kind: "c", fingerprint: Data(repeating: 1, count: 8), token: Data(repeating: 2, count: 16))
        let code = try await e.offerPerson(st.api, invite: inv, until: GistData.nowMs + 900_000, linkId: "L1",
                                           path: dir.appendingPathComponent("People/Jess").path, location: "docs:Gist/P#People/Jess",
                                           label: "Gist · Jess", preview: ConnectPreview(name: "Alex"), myName: " Alex ")
        XCTAssertEqual(code.name, "Alex")
        XCTAssertEqual(code.folderId, "gist-link-L1")
        let tag = EasyIds.tag(inv.token)
        try scanner(st, e, tag: tag, answer: nil)
        _ = await e.tickOffers(st.api)
        try scanner(st, e, tag: tag, answer: "no")
        let declined = await e.tickOffers(st.api)
        XCTAssertEqual(declined, [.person(link: "L1")])
        XCTAssertNil(st.folders["gist-link-L1"])
        XCTAssertFalse(e.isAuto("gist-link-L1"))
    }

    func testCancellingACode() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        _ = try await showDevicesCode(e, st)
        let tag = EasyIds.tag(invite.token)
        try scanner(st, e, tag: tag, answer: nil)
        _ = await e.tickOffers(st.api)
        await e.cancelOffer(st.api, "gist-devices-g1")
        XCTAssertTrue(e.openOffers().isEmpty)
        XCTAssertNil(st.folders[EasyIds.setupId(tag)])
        XCTAssertNil(st.devices["SCANNER"])
    }

    func testTheScanningSide() async throws {
        let st = FakeSyncthing("SCANNER"), e = easy("scanner")
        let code = EasyCode(invite: invite, deviceId: "ME", folderId: "gist-devices-g1")
        try await e.reach(st.api, code)
        let tag = EasyIds.tag(invite.token), setup = EasyIds.setupId(tag)
        XCTAssertEqual(st.name, tag)
        XCTAssertEqual(st.devices["ME"], "Gist")
        XCTAssertEqual(st.folders[setup]?.devices, ["ME"])
        XCTAssertNil(e.preview(code))
        // The other side's preview arrives.
        try Data(ConnectPreview(name: "Alex", device: "Pixel 8 Pro").encode().utf8)
            .write(to: e.setupDir(setup).appendingPathComponent(Handshake.offer))
        XCTAssertEqual(e.preview(code)?.device, "Pixel 8 Pro")

        // Yes: the answer is in the folder, then the real folder joins.
        st.connected = ["ME"]
        var joined = false
        let heard = try await e.answer(st.api, code, yes: true, waitSeconds: 3) {
            joined = true
            try await e.join(st.api, code, path: self.dir.appendingPathComponent("mine").path,
                             location: "docs:Gist/P#My devices", label: "Gist · My devices (Personal)")
        }
        XCTAssertTrue(heard)
        XCTAssertTrue(joined)
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, ["ME"])
        XCTAssertNil(st.folders[setup])
        XCTAssertTrue(e.isAuto("gist-devices-g1"))
    }

    func testTheScanningSidesNo() async throws {
        let st = FakeSyncthing("SCANNER"), e = easy("scanner")
        let code = EasyCode(invite: invite, deviceId: "ME", folderId: "gist-devices-g1")
        try await e.reach(st.api, code)
        let setup = EasyIds.setupId(EasyIds.tag(invite.token))
        // Its answer, as Android reads it.
        st.connected = []
        _ = try await e.answer(st.api, code, yes: false, waitSeconds: 0) {}
        XCTAssertNil(st.folders[setup])
        XCTAssertNil(st.devices["ME"], "it shares nothing with it now")
    }

    func testTheAnswerFileIsAndroids() async throws {
        let st = FakeSyncthing("SCANNERAAAAAA"), e = easy("scanner")
        let code = EasyCode(invite: invite, deviceId: "ME", folderId: "gist-devices-g1")
        try await e.reach(st.api, code)
        let setup = e.setupDir(EasyIds.setupId(EasyIds.tag(invite.token)))
        // Read it back before it's dropped: write it the way answer() does, check its name and JSON.
        let me = try await st.api.deviceId()
        XCTAssertEqual(Handshake.answerFile(me), "answer-scanner.json")
        try JSONText.data(JSONObject([("device", .string(me)), ("answer", .string("no"))]))
            .write(to: setup.appendingPathComponent(Handshake.answerFile(me)))
        let a = JSONText.object(try Data(contentsOf: setup.appendingPathComponent("answer-scanner.json")))
        XCTAssertEqual(a?.string("answer"), "no")
    }

    func testPathsAreSetAgainWhenTheContainerMoves() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        _ = try await showDevicesCode(e, st)
        st.folders["gist-devices-g1"]?.path = "/old/container/Documents/Gist/P/My devices"
        let moved = dir.appendingPathComponent("new/My devices").path
        await e.fixPaths(st.api) { $0 == "docs:Gist/P#My devices" ? moved : nil }
        XCTAssertEqual(st.folders["gist-devices-g1"]?.path, moved)
    }

    func testUnsharingForgetsDevicesNothingElseIsSharedWith() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        st.folders["A"] = ("/a", ["P1", "P2"])
        st.folders["B"] = ("/b", ["P2"])
        st.devices = ["P1": "", "P2": ""]
        e.markAuto("A", true)
        await e.unshare(st.api, "A")
        XCTAssertNil(st.folders["A"])
        XCTAssertNil(st.devices["P1"])
        XCTAssertNotNil(st.devices["P2"])
        XCTAssertFalse(e.isAuto("A"))
    }

    /// The two phones already know each other (connected for another profile, or another
    /// connection): the scanning one can't ask to connect by the tag, so it offers the code's
    /// setup folder, and that lets it in.
    func testAKnownDeviceIsLetInByOfferingTheSetupFolder() async throws {
        let st = FakeSyncthing("ME")
        let personal = easy("personal"), work = easy("work")
        // Personal's My devices, the first time: SCANNER is new and asks by the tag.
        _ = try await showDevicesCode(personal, st)
        let tag1 = EasyIds.tag(invite.token)
        try scanner(st, personal, tag: tag1, answer: nil)
        _ = await personal.tickOffers(st.api)
        try scanner(st, personal, tag: tag1, answer: "yes")
        _ = await personal.tickOffers(st.api)
        XCTAssertEqual(st.folders["gist-devices-g1"]?.devices, ["SCANNER"])

        // Work's My devices: SCANNER is known now, and doesn't ask to connect again.
        let inv2 = LinkInvite(kind: "d", fingerprint: Data(repeating: 4, count: 8), token: Data(repeating: 5, count: 16))
        _ = try await work.offerDevices(st.api, invite: inv2, until: GistData.nowMs + 900_000, group: "g2",
                                        path: dir.appendingPathComponent("Work/My devices").path, location: "docs:Gist/W#My devices",
                                        label: EasyConnect.devicesLabel("Work"), preview: ConnectPreview(name: "Alex"))
        let tag2 = EasyIds.tag(inv2.token), setup2 = EasyIds.setupId(tag2)
        _ = await work.tickOffers(st.api)
        XCTAssertEqual(st.folders[setup2]?.devices, [], "nothing offered yet: nobody let in")
        // It offers the setup folder (only a device with the code knows its id): let in to that only.
        st.pendingFolders[setup2] = ["SCANNER"]
        _ = await work.tickOffers(st.api)
        XCTAssertEqual(st.folders[setup2]?.devices, ["SCANNER"])
        XCTAssertEqual(st.folders["gist-devices-g2"]?.devices, [])
        XCTAssertEqual(st.devices["SCANNER"], tag1, "still the device it was")
        // Yes: Work's My devices too.
        try JSONText.data(JSONObject([("device", .string("SCANNER")), ("answer", .string("yes"))]))
            .write(to: work.setupDir(setup2).appendingPathComponent(Handshake.answerFile("SCANNER")))
        _ = await work.tickOffers(st.api)
        XCTAssertEqual(st.folders["gist-devices-g2"]?.devices, ["SCANNER"])
        XCTAssertEqual(work.takeResult("gist-devices-g2"), "yes")

        // And a person's connection between the same two phones, from Personal.
        let inv3 = LinkInvite(kind: "c", fingerprint: Data(repeating: 6, count: 8), token: Data(repeating: 7, count: 16))
        _ = try await personal.offerPerson(st.api, invite: inv3, until: GistData.nowMs + 900_000, linkId: "L9",
                                           path: dir.appendingPathComponent("People/Jess").path, location: "docs:Gist/P#People/Jess",
                                           label: "Gist · Jess", preview: ConnectPreview(name: "Alex"), myName: "Alex")
        let setup3 = EasyIds.setupId(EasyIds.tag(inv3.token))
        st.pendingFolders[setup3] = ["SCANNER"]
        _ = await personal.tickOffers(st.api)
        XCTAssertEqual(st.folders[setup3]?.devices, ["SCANNER"])
        try JSONText.data(JSONObject([("device", .string("SCANNER")), ("answer", .string("yes"))]))
            .write(to: personal.setupDir(setup3).appendingPathComponent(Handshake.answerFile("SCANNER")))
        _ = await personal.tickOffers(st.api)
        XCTAssertEqual(st.folders["gist-link-L9"]?.devices, ["SCANNER"])
        // Each profile's folders, each with the other phone only.
        XCTAssertTrue(personal.isAuto("gist-devices-g1") && personal.isAuto("gist-link-L9") && !personal.isAuto("gist-devices-g2"))
        XCTAssertTrue(work.isAuto("gist-devices-g2") && !work.isAuto("gist-devices-g1"))
    }

    func testOfferingAnotherFolderOrBeingUnknownDoesntLetADeviceIn() async throws {
        let st = FakeSyncthing("ME"), e = easy("me")
        st.devices["KNOWN"] = "gist-ec-old"
        _ = try await showDevicesCode(e, st)
        let setup = EasyIds.setupId(EasyIds.tag(invite.token))
        // A known device offering some other folder, and an unknown one offering this one.
        st.pendingFolders["gist-hs-guessed"] = ["KNOWN"]
        st.pendingFolders[setup] = ["STRANGER"]
        _ = await e.tickOffers(st.api)
        XCTAssertEqual(st.folders[setup]?.devices, [])
        XCTAssertNil(st.devices["STRANGER"])
    }

    func testStatus() {
        XCTAssertEqual(EasyConnect.status(connected: 0), "Automatic connections are on: not connected to another device right now")
        XCTAssertEqual(EasyConnect.status(connected: 1), "Automatic connections are on: connected to 1 other device")
        XCTAssertEqual(EasyConnect.status(connected: 2), "Automatic connections are on: connected to 2 other devices")
    }
}

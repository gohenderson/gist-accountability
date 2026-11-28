import XCTest
@testable import GistCore

/// Manual connections, confirmed first: the side showing a code puts its preview in the folder
/// (readable only with the code); "Not this one" leaves a mark, and the code is withdrawn on
/// the next sync. And each profile's folder in the Gist folder. As on Android.
final class ManualConfirmTests: XCTestCase {
    private var dir: URL!
    private let open: (String) throws -> LinkFolder = { FileFolder(URL(fileURLWithPath: $0)) }

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("confirm-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: dir)
    }

    func testAPersonSeesThePreviewAndNotThisOneWithdrawsTheCode() throws {
        let alex = Connections(prefs: MemoryPrefs(), openFolder: open)
        alex.myName = "Alex"
        let jess = Connections(prefs: MemoryPrefs(), openFolder: open)
        jess.myName = "Jess"
        var alexData = GistData(checkins: [])
        let l = try alex.invite(folder: dir.path)
        let (inv, _) = try XCTUnwrap(alex.invitation(l))
        let f = try open(dir.path)
        try Handshake.putPreview(f, token: inv.token, ConnectPreview(name: "Alex", device: "Pixel 8 Pro"))

        // Jess, with the code: who it is, before anything is saved.
        XCTAssertEqual(jess.findInvited([dir.path], inv), dir.path)
        XCTAssertEqual(Handshake.preview(f, token: inv.token)?.name, "Alex")
        XCTAssertNil(Handshake.preview(f, token: Data(repeating: 1, count: 16)), "not without the code")
        XCTAssertTrue(jess.all.isEmpty)

        // Not this one: Alex's next sync withdraws the code.
        try Handshake.decline(f, token: inv.token)
        XCTAssertTrue(Handshake.declined(f, token: inv.token))
        alex.sync(&alexData)
        XCTAssertNil(alex.get(l.id))
        XCTAssertNil(f.read(Handshake.preview))
        XCTAssertNil(f.read(Handshake.declined))
    }

    func testAMarkWithoutTheCodeWithdrawsNothing() throws {
        let alex = Connections(prefs: MemoryPrefs(), openFolder: open)
        var data = GistData(checkins: [])
        let l = try alex.invite(folder: dir.path)
        try open(dir.path).write(Handshake.declined, Handshake.declineMark(Data(repeating: 7, count: 16)))
        XCTAssertEqual(alex.withdrawDeclined(&data), [])
        XCTAssertNotNil(alex.get(l.id))
    }

    func testCancellingAPersonsCode() throws {
        let alex = Connections(prefs: MemoryPrefs(), openFolder: open)
        var data = GistData(checkins: [])
        let l = try alex.invite(folder: dir.path)
        let (inv, _) = try XCTUnwrap(alex.invitation(l))
        try Handshake.putPreview(try open(dir.path), token: inv.token, ConnectPreview(name: "Alex"))
        alex.cancel(l, data: &data)
        XCTAssertNil(alex.get(l.id))
        XCTAssertNil(try open(dir.path).read(Handshake.preview))
    }

    func testNotThisOneWithdrawsYourDevicesCode() throws {
        let media = FileManager.default.temporaryDirectory.appendingPathComponent("media-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: media) }
        func device(_ name: String) -> Devices {
            Devices(prefs: MemoryPrefs(), openFolder: open, connections: Connections(prefs: MemoryPrefs(), openFolder: open),
                    mediaRoot: media, defaultName: name)
        }
        let phone = device("Phone"), tablet = device("Tablet")
        var phoneData = GistData(checkins: []), tabletData = GistData(checkins: [])
        try phone.setUp(folder: dir.path, data: &phoneData)
        let (inv, _) = try XCTUnwrap(phone.invitation())
        XCTAssertEqual(phone.openInvitation(), inv)
        let f = try open(dir.path)
        try Handshake.putPreview(f, token: inv.token, ConnectPreview(name: "Alex", device: "Phone", sample: ["Water"], count: 1))
        XCTAssertEqual(Handshake.preview(f, token: inv.token)?.sample, ["Water"])

        try Handshake.decline(f, token: inv.token)
        _ = try phone.sync(&phoneData)
        XCTAssertNil(phone.openInvitation())
        XCTAssertNil(f.read(Handshake.declined))

        // Too late to use the code now: the tablet is never let in.
        try tablet.join(folder: dir.path, invite: inv, data: &tabletData)
        _ = try phone.sync(&phoneData)
        _ = try tablet.sync(&tabletData)
        XCTAssertFalse(tablet.ready)
    }

    // MARK: The profile's folder

    func testEachProfileHasAFolderOfItsOwnInTheGistFolder() {
        let base = dir.path + "/Gist"
        let personal = GistFolder(prefs: MemoryPrefs(), openFolder: open, profileId: "",
                                  profileName: { "Personal" }, base: { base })
        XCTAssertEqual(personal.root, base + "/Personal - crti")
        XCTAssertEqual(personal.devices(), base + "/Personal - crti#My devices")
        // The name stays when the profile's renamed.
        let prefs = MemoryPrefs()
        var name = "Work: mine"
        let work = GistFolder(prefs: prefs, openFolder: open, profileId: "a1b2c3d4e5f6a7b8", profileName: { name }, base: { base })
        XCTAssertEqual(work.folderName(), "Work mine - 99vb")
        name = "Office"
        XCTAssertEqual(work.folderName(), "Work mine - 99vb")
        // A clash with another profile's folder (in any case): a longer code.
        let clash = GistFolder(prefs: MemoryPrefs(), openFolder: open, profileId: "a1b2c3d4e5f6a7b8",
                               profileName: { "Work mine" }, otherNames: { ["work MINE - 99vb"] }, base: { base })
        XCTAssertEqual(clash.folderName(), "Work mine - 99vb6r")
        // A folder picked in Files stands in for it.
        work.picked = "bm:x"
        XCTAssertEqual(work.root, "bm:x")
        work.picked = nil
        XCTAssertEqual(work.root, base + "/Work mine - 99vb")
    }

    func testTheCodeIsAndroids() {
        XCTAssertEqual(GistFolder.code("", 16), "crtiymu3cvsid5ue")
        XCTAssertEqual(GistFolder.code("a1b2c3d4e5f6a7b8", 16), "99vb6rzwyv7rb3zm")
    }

    func testAnswerWaitsForConfirmingAgain() {
        let gf = GistFolder(prefs: MemoryPrefs(), openFolder: open)
        gf.waiting = "c:ABCD"
        gf.waitingConfirmed = true
        XCTAssertTrue(gf.waitingConfirmed)
        gf.waiting = "d:EFGH"
        XCTAssertFalse(gf.waitingConfirmed, "a new code is asked about again")
    }
}

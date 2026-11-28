import XCTest
@testable import GistCore

/// Profiles: separate setups in one database, as on Android.
final class ProfilesTests: XCTestCase {
    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("profiles-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: dir)
    }

    private func open() throws -> GistDB { try GistDB(path: dir.appendingPathComponent("gist.db").path) }

    func testTheFirstProfileIsAlwaysThere() throws {
        let db = try open()
        XCTAssertEqual(Profiles.all(db), [Profile(id: "", name: "Personal")])
        XCTAssertEqual(Profiles.current(db), "")
        try db.exec("DELETE FROM profile")
        XCTAssertEqual(Profiles.all(db), [Profile(id: "", name: "Personal")])
    }

    func testANewProfileStartsEmptyAndComesLast() throws {
        let db = try open()
        let work = try Profiles.add(db, "  Work ")
        let home = try Profiles.add(db, "")
        XCTAssertEqual(work.name, "Work")
        XCTAssertEqual(home.name, "Profile")
        XCTAssertEqual(work.id.count, 16)
        XCTAssertEqual(Profiles.all(db).map(\.name), ["Personal", "Work", "Profile"])
        // Empty, not the first-run examples; and it stays empty after loading again.
        XCTAssertEqual(GistStore(db: db, profile: work.id).load().checkins, [])
        XCTAssertEqual(GistStore(db: db, profile: work.id).load().checkins, [])
        // The first profile still gets the examples.
        XCTAssertFalse(GistStore(db: db).load().checkins.isEmpty)
    }

    func testSwitching() throws {
        let db = try open()
        let work = try Profiles.add(db, "Work")
        Profiles.setCurrent(db, work.id)
        XCTAssertEqual(Profiles.current(db), work.id)
        Profiles.setCurrent(db, "nope")
        XCTAssertEqual(Profiles.current(db), work.id)
        // A current profile that's gone: the first one.
        db.setState("currentProfile", "gone")
        XCTAssertEqual(Profiles.current(db), "")
    }

    func testRenaming() throws {
        let db = try open()
        let work = try Profiles.add(db, "Work")
        try Profiles.rename(db, work.id, " Office ")
        try Profiles.rename(db, work.id, "  ")
        XCTAssertEqual(Profiles.name(db, work.id), "Office")
        try db.exec("DELETE FROM profile WHERE id = ''")
        try Profiles.rename(db, "", "Home")
        XCTAssertEqual(Profiles.all(db).first, Profile(id: "", name: "Home"))
    }

    func testDeletingTakesEverythingItKept() throws {
        let db = try open()
        let work = try Profiles.add(db, "Work")
        let store = GistStore(db: db, profile: work.id)
        var d = store.load()
        d.checkins = [Checkin(id: "w1", name: "Standup", times: [AlarmTime(9, 0)])]
        d.markDone(day: "2026-11-01", checkinId: "w1", time: "09:00")
        try store.save(d)
        try store.setPending([Pending(checkinId: "w1", day: "2026-11-02", time: "09:00")])
        DBDefaults(db, profile: work.id).set("x", forKey: "startTab")
        let personal = GistStore(db: db).load()

        XCTAssertFalse(Profiles.canRemove(db, ""))
        Profiles.setCurrent(db, work.id)
        XCTAssertFalse(Profiles.canRemove(db, work.id))
        XCTAssertFalse(try Profiles.remove(db, work.id))
        Profiles.setCurrent(db, "")
        XCTAssertTrue(try Profiles.remove(db, work.id))

        XCTAssertEqual(Profiles.all(db).map(\.id), [""])
        for t in GistDB.profileTables {
            XCTAssertEqual(db.query("SELECT COUNT(*) AS n FROM \(t) WHERE profile_id = ?", [.text(work.id)]).first?.int("n"), 0, t)
        }
        XCTAssertNil(db.state("started:\(work.id)"))
        XCTAssertEqual(GistStore(db: db).load().checkins, personal.checkins)
        XCTAssertFalse(try Profiles.remove(db, "missing"))
    }

    func testProfilesKeepTheirOwnThings() throws {
        let db = try open()
        let work = try Profiles.add(db, "Work")
        DBDefaults(db).set("tasks", forKey: "startTab")
        DBDefaults(db, profile: work.id).set("backlog", forKey: "startTab")
        XCTAssertEqual(DBDefaults(db).string(forKey: "startTab"), "tasks")
        XCTAssertEqual(DBDefaults(db, profile: work.id).string(forKey: "startTab"), "backlog")
        DBPrefs(db, ns: "gist-links", profile: work.id).set("me", "Sam")
        XCTAssertNil(DBPrefs(db, ns: "gist-links").string("me"))
    }

    func testLettersAndColorsMatchAndroid() {
        XCTAssertEqual(Profiles.initial(" work"), "W")
        XCTAssertEqual(Profiles.initial("(42) things"), "4")
        XCTAssertEqual(Profiles.initial("éclair"), "É")
        XCTAssertEqual(Profiles.initial("  "), "?")
        // Java's "default".hashCode() = 1544803905; floorMod 7 = 1.
        XCTAssertEqual(Profiles.colorIndex(""), 1)
        XCTAssertEqual(Profiles.colorIndex("work"), 6)
        // A negative hash still lands in the palette (floorMod).
        XCTAssertEqual(Profiles.colorIndex("a1b2c3d4e5f6a7b8"), 5)
    }
}

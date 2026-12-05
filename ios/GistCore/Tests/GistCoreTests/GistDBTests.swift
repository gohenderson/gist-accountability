import XCTest
@testable import GistCore

/// The database (gist.db): the same tables as Android's, and everything the app keeps going in
/// and coming back out the same.
final class GistDBTests: XCTestCase {
    private var dir: URL!

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("gistdb-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: dir)
    }

    private func open() throws -> GistDB { try GistDB(path: dir.appendingPathComponent("gist.db").path) }

    /// SQL with its comments gone and its spacing made the same: statement by statement.
    static func statements(_ sql: String) -> [String] {
        sql.components(separatedBy: "\n").filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("--") }
            .joined(separator: " ").components(separatedBy: ";")
            .map { $0.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ") }
            .map { $0.replacingOccurrences(of: "( ", with: "(").replacingOccurrences(of: " )", with: ")") }
            .filter { !$0.isEmpty }
    }

    func testTheSchemaIsAndroids() throws {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { url.deleteLastPathComponent() }
        let shared = try String(contentsOf: url.appendingPathComponent("shared/db/schema.sql"), encoding: .utf8)
        XCTAssertEqual(Self.statements(GistDB.schema.joined(separator: ";\n")), Self.statements(shared))
    }

    func testAVersion1DatabaseGetsNotes() throws {
        // A database from before notes: no is_note or note_id.
        do {
            let db = try open()
            try db.exec("ALTER TABLE checkin DROP COLUMN note_id")
            try db.exec("ALTER TABLE checkin DROP COLUMN is_note")
            try db.exec("DROP TABLE comment")
            try db.exec("DROP TABLE pending_effect")
            try db.exec("PRAGMA user_version = 1")
        }
        var task = Checkin(id: "t", name: "Wash", times: [])
        task.seeNote = "n"
        let data = GistData(checkins: [Checkin.newNote(id: "n", name: "Rules"), task])
        try GistStore(db: try open()).save(data)
        let back = GistStore(db: try open()).load()
        XCTAssertTrue(try XCTUnwrap(back.checkin("n")).isNote)
        XCTAssertEqual(back.checkin("t")?.seeNote, "n")
        XCTAssertEqual(try open().query("PRAGMA user_version").first?.int("user_version"), GistDB.version)
    }

    func testAVersion2DatabaseGetsComments() throws {
        do {
            let db = try open()
            try db.exec("DROP TABLE comment")
            try db.exec("DROP TABLE pending_effect")
            try db.exec("PRAGMA user_version = 2")
        }
        let db = try open()
        XCTAssertEqual(db.query("PRAGMA user_version").first?.int("user_version"), GistDB.version)
        let names = Set(db.query("SELECT name FROM sqlite_master WHERE type IN ('table', 'index')").map { $0.str("name") })
        XCTAssertTrue(names.isSuperset(of: ["comment", "comment_thread"]))
        let comments = Comments(db: db)
        let c = try XCTUnwrap(comments.add("c", "Nice"))
        XCTAssertEqual(comments.get(c.id)?.text, "Nice")
    }

    func testAVersion3DatabaseGetsEffects() throws {
        do {
            let db = try open()
            try db.exec("DROP TABLE pending_effect")
            try db.exec("PRAGMA user_version = 3")
        }
        let db = try open()
        XCTAssertEqual(db.query("PRAGMA user_version").first?.int("user_version"), GistDB.version)
        XCTAssertTrue(db.query("SELECT name FROM sqlite_master WHERE type = 'table'").map { $0.str("name") }.contains("pending_effect"))
    }

    func testANewDatabaseHasTheFirstProfile() throws {
        let db = try open()
        XCTAssertEqual(db.query("SELECT id, name FROM profile").map { [$0.str("id"), $0.str("name")] }, [["", "Personal"]])
        XCTAssertEqual(db.query("PRAGMA user_version").first?.int("user_version"), GistDB.version)
        XCTAssertEqual(db.query("PRAGMA foreign_keys").first?.int("foreign_keys"), 1)
        // Opened again: kept as it is.
        db.setState("x", "1")
        let again = try open()
        XCTAssertEqual(again.state("x"), "1")
        XCTAssertEqual(again.query("SELECT COUNT(*) AS n FROM profile").first?.int("n"), 1)
    }

    func testATransactionThatFailsLeavesNothing() throws {
        let db = try open()
        struct Oops: Error {}
        XCTAssertThrowsError(try db.tx {
            db.setState("a", "1")
            try db.tx { db.setState("b", "2") } // joins the outer one
            throw Oops()
        })
        XCTAssertNil(db.state("a"))
        XCTAssertNil(db.state("b"))
        try db.tx { db.setState("c", "3") }
        XCTAssertEqual(db.state("c"), "3")
    }

    /// Every feature (the shared sample backup, with its history), in and back out.
    private func everyFeature() throws -> GistData {
        let contents = try Backup.parse(try String(contentsOf: SharedBackupTests.samples.appendingPathComponent("every-feature.yaml"),
                                                   encoding: .utf8))
        var data = GistData(checkins: [])
        Backup.importing(contents, choices: contents.checkins.map { Backup.ImportChoice($0.id, mode: .new, withHistory: true) },
                         into: &data)
        // What a backup doesn't carry: sharing, assignments, links, sync stamps, typed answers.
        data.update(data.checkins[0].id) { c in
            c.sharedWith = ["link-a", "link-b"]
            c.assignee = "link-a"
            c.updatedAt = 1764000000000
        }
        data.update(data.checkins[1].id) { c in
            c.linkedFrom = "link-a/their-id"
            c.linkedAssignee = "me"
            c.linkedGone = true
            c.linkedDoneAt = 1764000000001
            c.doneBy = "Jess"
        }
        data.deleted = ["gone1": 1764000000002]
        data.orderAt = 1764000000003
        return data
    }

    func testEverythingComesBackTheSame() throws {
        let data = try everyFeature()
        XCTAssertFalse(data.results.isEmpty, "the sample has history")
        try GistStore(db: try open()).save(data)
        let back = GistStore(db: try open()).load()
        XCTAssertEqual(back.checkins, data.checkins)
        XCTAssertEqual(back.results, data.results)
        XCTAssertEqual(back.deleted, data.deleted)
        XCTAssertEqual(back.orderAt, data.orderAt)
    }

    func testOnlyWhatChangedIsWritten() throws {
        let db = try open()
        let store = GistStore(db: db)
        var data = try everyFeature()
        try store.save(data)
        // A result changed, one taken away, one new, with typed answers and a sync stamp.
        let day = data.results.keys.sorted().first!
        let id = data.results[day]!.keys.sorted().first!
        let time = data.results[day]![id]!.keys.sorted().first!
        data.results[day]![id]![time] = SlotResult(SlotResult.skipped)
        let lastDay = data.results.keys.sorted().last!
        data.results[lastDay] = nil
        var r = SlotResult(SlotResult.answered, answers: ["soda": false], values: ["weight": "182.4", "note": ""],
                           rangAt: 1764000000000, took: Took(start: 4, steps: 30))
        r.w = 1764000000009
        data.results["2026-11-28", default: [:]]["wake01", default: [:]]["07:00"] = r
        try store.save(data)
        XCTAssertEqual(GistStore(db: db).load().results, data.results)
        // The list emptied: it stays empty (not the sample check-ins of a new install).
        data.checkins = []
        try store.save(data)
        XCTAssertEqual(GistStore(db: db).load().checkins, [])
    }

    func testANewProfileStartsWithWhatItsGiven() throws {
        let db = try open()
        let d = GistStore(db: db).load(fresh: { GistData(checkins: [Checkin(id: "x", name: "First")]) })
        XCTAssertEqual(d.checkins.map { $0.id }, ["x"])
        XCTAssertEqual(GistStore(db: db).load().checkins.map { $0.id }, ["x"], "saved, so not fresh again")
    }

    func testWhatsWaiting() throws {
        let db = try open()
        let store = GistStore(db: db)
        let a = Pending(checkinId: "a", day: "2026-11-28", time: "07:00")
        let b = Pending(checkinId: "b", day: "2026-11-28", time: "08:00", practice: true)
        try store.setPending([b, a, b])
        XCTAssertEqual(GistStore(db: db).pending(), [b, a], "in order, once each")
        try store.setPending([])
        XCTAssertEqual(GistStore(db: db).pending(), [])
    }

    func testSettings() throws {
        let db = try open()
        let prefs = DBPrefs(db, ns: "gist-links")
        prefs.set("name", "Alex")
        XCTAssertEqual(DBPrefs(db, ns: "gist-links").string("name"), "Alex")
        XCTAssertNil(DBPrefs(db, ns: "gist-devices").string("name"), "each part on its own")
        prefs.clear()
        XCTAssertNil(prefs.string("name"))

        let d = DBDefaults(db)
        d.set("tasks", forKey: "startTab")
        d.set(false, forKey: "ringHere")
        d.set(["Home", "Work", "Errands"], forKey: "groupOrder")
        d.set(42, forKey: "n")
        d.encode(["a": 1], forKey: "stamps")
        let e = DBDefaults(db)
        XCTAssertEqual(e.string(forKey: "startTab"), "tasks")
        XCTAssertEqual(e.bool(forKey: "ringHere"), false)
        XCTAssertNil(e.bool(forKey: "never"))
        XCTAssertEqual(e.stringArray(forKey: "groupOrder"), ["Home", "Work", "Errands"], "in its order")
        XCTAssertEqual(e.int(forKey: "n"), 42)
        XCTAssertEqual(e.decode([String: Int].self, forKey: "stamps"), ["a": 1])
        e.removeObject(forKey: "startTab")
        XCTAssertNil(DBDefaults(db).string(forKey: "startTab"))
    }
}

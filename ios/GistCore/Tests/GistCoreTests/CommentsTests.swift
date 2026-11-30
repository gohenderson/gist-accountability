import XCTest
@testable import GistCore

/// Comments: yours (written, edited, deleted), on your devices, and between two people (Alex and
/// Jess, each with their own database) through a connection's folder, as on Android.
final class CommentsTests: XCTestCase {
    private var dir: URL!
    private var alex: Connections!
    private var jess: Connections!
    private var alexComments: Comments!
    private var jessComments: Comments!
    private var alexData = GistData(checkins: [])
    private var jessData = GistData(checkins: [])

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("comments-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir.appendingPathComponent("folder"), withIntermediateDirectories: true)
        let open: (String) throws -> LinkFolder = { FileFolder(URL(fileURLWithPath: $0)) }
        alex = Connections(prefs: MemoryPrefs(), openFolder: open)
        jess = Connections(prefs: MemoryPrefs(), openFolder: open)
        alex.myName = "Alex"
        jess.myName = "Jess"
        alexComments = Comments(db: try GistDB(path: dir.appendingPathComponent("alex.db").path))
        jessComments = Comments(db: try GistDB(path: dir.appendingPathComponent("jess.db").path))
        alexComments.myName = { "Alex" }
        jessComments.myName = { "Jess" }
        alex.comments = alexComments
        jess.comments = jessComments
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: dir)
    }

    private func connect() throws -> String {
        let folder = dir.appendingPathComponent("folder").path
        let a = try alex.invite(folder: folder)
        let (inv, _) = try XCTUnwrap(alex.invitation(a))
        _ = try jess.join(folder: folder, invite: inv)
        alex.sync(&alexData)
        return a.id
    }

    private func syncBoth() {
        alex.sync(&alexData)
        jess.sync(&jessData)
        alex.sync(&alexData)
        jess.sync(&jessData)
    }

    func testYoursCanBeWrittenEditedAndDeleted() throws {
        let c = try XCTUnwrap(alexComments.add("c", "  Good start  ", now: 1_000))
        XCTAssertEqual(c.text, "Good start")
        XCTAssertNil(alexComments.add("c", "   "))
        XCTAssertEqual(alexComments.unread("c"), 0, "yours aren't new to you")
        XCTAssertTrue(alexComments.edit(c.id, "Great start", now: 2_000))
        XCTAssertEqual(alexComments.get(c.id)?.text, "Great start")
        XCTAssertTrue(try XCTUnwrap(alexComments.get(c.id)).edited)
        XCTAssertTrue(alexComments.delete(c.id, now: 3_000))
        XCTAssertTrue(alexComments.on("c").isEmpty)
        XCTAssertEqual(alexComments.get(c.id)?.deleted, true, "kept as a tombstone, so the delete spreads")
    }

    func testDeletingACheckinTakesItsComments() throws {
        let db = try GistDB(path: dir.appendingPathComponent("store.db").path)
        let store = GistStore(db: db)
        let comments = Comments(db: db)
        try store.save(GistData(checkins: [Checkin(id: "c", name: "Daily", times: [])]))
        comments.add("c", "On it")
        _ = store.load()
        try store.save(GistData(checkins: []))
        XCTAssertTrue(comments.all().isEmpty)
    }

    func testYourDevicesTakeTheLaterChange() throws {
        let mine = Comment(id: "k1", thread: "c", text: "From my tablet", authorName: "Alex", mine: true, at: 1_000)
        let hers = Comment(id: "k2", thread: "c", text: "From Jess", authorName: "Jess", mine: false, via: "l1", at: 1_100)
        let items = ["k:k1": JSONText.string(mine.json), "k:k2": JSONText.string(hers.json)]
        let news = try XCTUnwrap(alexComments.takeDeviceItems(items, now: 5_000))
        XCTAssertEqual(news.map { $0.id }, ["k2"], "only someone else's is news")
        XCTAssertEqual(alexComments.on("c").map { $0.text }, ["From my tablet", "From Jess"])
        XCTAssertEqual(alexComments.unread("c"), 1)
        alexComments.markSeen("c", now: 6_000)
        XCTAssertEqual(alexComments.unread("c"), 0)
        XCTAssertNil(alexComments.takeDeviceItems(items), "an older copy changes nothing")
        var edited = mine
        edited.text = "Edited"
        edited.updatedAt = 2_000
        XCTAssertNotNil(alexComments.takeDeviceItems(["k:k1": JSONText.string(edited.json)]))
        XCTAssertEqual(alexComments.get("k1")?.text, "Edited")
        XCTAssertNil(alexComments.takeDeviceItems(["k:k9": JSONText.string(Comment(id: "k9", thread: "gone", text: "x", authorName: "",
                                                                                     mine: true, at: 1).json)], gone: ["gone"]))
        XCTAssertEqual(Set(alexComments.deviceItems().keys), ["k:k1", "k:k2"])
    }

    /// shared/sync/files/comments.json: comments as each app sends them (Android's CommentsTest reads it too).
    func testTheSharedSamples() throws {
        let v = try XCTUnwrap(JSONText.object(try Data(contentsOf: SyncVectorsTests.shared.appendingPathComponent("comments.json"))))
        func items(_ k: String) -> [String: String] {
            Dictionary(uniqueKeysWithValues: (v.object(k)?.pairs ?? []).map { ($0.0, JSONText.string($0.1)) })
        }
        let mine: [Checkin] = (v.array("mine") ?? []).compactMap { $0.objectValue }.map { o in
            var c = Checkin(id: o.string("id"), name: o.string("id"), times: [])
            c.sharedWith = Set((o.array("sharedWith") ?? []).compactMap { $0.stringValue })
            return c
        }
        XCTAssertNotNil(alexComments.takeLinkItems(v.string("linkId"), items("link"), mine))
        for (thread, texts) in try XCTUnwrap(v.object("expect")).pairs {
            XCTAssertEqual(alexComments.on(thread).map { $0.text }, (texts.arrayValue ?? []).compactMap { $0.stringValue }, thread)
        }
        XCTAssertEqual(alexComments.get("j3")?.deleted, true)
        // From your other device: yours stays yours; one already here from the connection is only updated if newer.
        XCTAssertNotNil(alexComments.takeDeviceItems(items("device")))
        XCTAssertEqual(alexComments.get("k1")?.mine, true)
        XCTAssertEqual(alexComments.on("walk").map { $0.text }, ["From my tablet", "Nice walk"])
    }

    func testBothSidesSeeTheSameThreadAndChangeOnlyTheirOwn() throws {
        let linkId = try connect()
        var walk = Checkin(id: "walk", name: "Walk", times: [])
        walk.sharedWith = [linkId]
        alexData.checkins = [walk, Checkin(id: "private", name: "Private", times: [])]
        syncBoth()
        // Jess sees Alex's walk; comments aren't among what's shared.
        let shared = jess.shared(try XCTUnwrap(jess.get(linkId)))
        XCTAssertEqual(shared.map { $0.id }, ["walk"])
        let hers = Comments.thread(linkId, shared[0])
        // She comments; he sees it on his own walk, as new.
        let j = try XCTUnwrap(jessComments.add(hers, "Nice walk"))
        var heard: [Comment] = []
        alexComments.onNew = { heard += $0 }
        syncBoth()
        XCTAssertEqual(alexComments.on("walk").map { $0.text }, ["Nice walk"])
        XCTAssertEqual(alexComments.on("walk").first?.authorName, "Jess")
        XCTAssertEqual(heard.map { $0.id }, [j.id])
        XCTAssertEqual(alexComments.unread("walk"), 1)
        // He replies; she sees both, his as his.
        let a = try XCTUnwrap(alexComments.add("walk", "Thanks"))
        syncBoth()
        XCTAssertEqual(jessComments.on(hers).map { $0.text }, ["Nice walk", "Thanks"])
        XCTAssertEqual(jessComments.get(a.id)?.mine, false)
        XCTAssertEqual(jessComments.get(j.id)?.mine, true, "hers came back but stays hers")
        // Each edits and deletes only their own.
        XCTAssertFalse(jessComments.edit(a.id, "Changed by Jess"))
        XCTAssertTrue(jessComments.edit(j.id, "Lovely walk"))
        XCTAssertTrue(alexComments.delete(a.id))
        syncBoth()
        XCTAssertEqual(alexComments.on("walk").map { $0.text }, ["Lovely walk"])
        XCTAssertEqual(jessComments.on(hers).map { $0.text }, ["Lovely walk"])
        // A comment on something not shared with her isn't taken.
        let forged = JSONObject([("on", .string("private")), ("item", .string("you")), ("name", .string("Jess")),
                                 ("text", .string("Peeking")), ("at", .int(1)), ("updatedAt", .int(1))])
        XCTAssertNil(alexComments.takeLinkItems(linkId, ["~c:forged": JSONText.string(forged)], alexData.checkins))
        XCTAssertTrue(alexComments.on("private").isEmpty)
    }
}
